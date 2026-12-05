package cox.tui

import cox.pluginapi.CommandDecl
import cox.pluginapi.CommandOut
import cox.pluginapi.NoticeLevel
import cox.pluginapi.RenderIn
import cox.pluginapi.Slot
import cox.pluginapi.Widget
import cox.protocol.COMMANDS
import cox.protocol.Level
import cox.protocol.Submission
import cox.sanitize.sanitize

/** Columns one plugin status segment may fill (PL§8). */
public const val SEGMENT_COLS: Int = 24

/** `cox_render` misses in a row that stop a slot for the session (PL§8). */
public const val MAX_MISSES: Int = 3

/** Rows the panel slot may fill above the composer (PL§8). */
public const val PANEL_ROWS: Int = 8

/** One plugin slot and its last good render; a slow render never blanks it. */
public data class PluginSlot(
    val plugin: String,
    val slot: Slot,
    val widget: Widget? = null,
    /** Misses in a row; [MAX_MISSES] stops the slot. */
    val misses: Int = 0,
) {
    val stopped: Boolean get() = misses >= MAX_MISSES
}

/**
 * Folds one [PluginMsg] (the archive's `status::on_plugin` and the plugin arms of `state::update`). A render is asked
 * for only when a slot is declared, becomes visible, is redrawn or the terminal resizes, never while drawing.
 */
internal fun onPlugin(
    state: State,
    msg: PluginMsg,
): List<Cmd> =
    when (msg) {
        is PluginMsg.Declare -> declare(state, msg)
        is PluginMsg.Redraw -> renderRequests(state, msg.plugin)
        is PluginMsg.Rendered -> answered(state, msg.plugin, msg.slot) { it.copy(widget = msg.widget, misses = 0) }
        is PluginMsg.Missed -> answered(state, msg.plugin, msg.slot) { it.copy(misses = it.misses + 1) }
        is PluginMsg.Command -> commandOut(state, msg.plugin, msg.out)
        is PluginMsg.ItemRendered -> emptyList<Cmd>().also { ItemRenders.rendered(state, msg.cell, msg.widget) }
    }

private fun declare(
    state: State,
    msg: PluginMsg.Declare,
): List<Cmd> {
    val id = msg.plugin
    // The palette shows a plugin's commands as `/<id>:<name>`; the name is the plugin's, so it is sanitized.
    val commands = msg.commands.map { CommandDecl("$id:${sanitize(it.name)}", sanitize(it.description)) }
    val others = state.pluginCommands.filter { !it.name.startsWith("$id:") }
    state.pluginCommands = others + commands.distinctBy { it.name }
    state.keymap.declarePluginKeys(id, msg.keys)
    ItemRenders.declare(state, id, msg.renderers)
    for (slot in msg.slots) {
        if (state.pluginSlots.none { it.plugin == id && it.slot == slot }) state.pluginSlots += PluginSlot(id, slot)
    }
    return renderRequests(state, id)
}

// A stopped slot ignores even a late answer, so its "slow" mark stays.
private fun answered(
    state: State,
    plugin: String,
    slot: Slot,
    change: (PluginSlot) -> PluginSlot,
): List<Cmd> {
    val at = state.pluginSlots.indexOfFirst { it.plugin == plugin && it.slot == slot }
    if (at >= 0 && !state.pluginSlots[at].stopped) state.pluginSlots[at] = change(state.pluginSlots[at])
    return emptyList()
}

/** [plugin]'s last good render of [slot]; nothing for a stopped slot or one not rendered yet. */
public fun pluginWidget(
    state: State,
    plugin: String,
    slot: Slot,
): Widget? = state.pluginSlots.firstOrNull { it.plugin == plugin && it.slot == slot && !it.stopped }?.widget

/** A render request for every live, visible slot, or only [plugin]'s. */
internal fun renderRequests(
    state: State,
    plugin: String? = null,
): List<Cmd> =
    state.pluginSlots
        .filter { !it.stopped && (plugin == null || it.plugin == plugin) && visible(state, it) }
        .map {
            val (width, height) = area(state, it.slot)
            Cmd.Plugin(PluginRequest.Render(it.plugin, RenderIn(it.slot, width.toUShort(), height.toUShort())))
        }

// The panel and the overlay render only once they are shown: a slot that is not on screen is never asked for.
private fun visible(
    state: State,
    slot: PluginSlot,
): Boolean =
    when (slot.slot) {
        Slot.StatusLeft, Slot.StatusRight -> true
        Slot.Panel -> state.pluginPanel == slot.plugin
        Slot.Overlay -> (state.modal as? Modal.Plugin)?.id == slot.plugin
        Slot.DesktopInspector -> false
    }

// The area a render offers, so the plugin lays its tree out for the space it will get.
private fun area(
    state: State,
    slot: Slot,
): Pair<Int, Int> =
    when (slot) {
        Slot.StatusLeft, Slot.StatusRight -> SEGMENT_COLS to 1
        Slot.Panel -> state.term.first to PANEL_ROWS
        Slot.Overlay -> state.term
        Slot.DesktopInspector -> 0 to 0
    }

/**
 * A `cox_command` or `cox_key` answer. It is closed on purpose: a plugin may submit a prompt as the user would type
 * it, compact, show its panel or overlay, or say something, and nothing else.
 */
private fun commandOut(
    state: State,
    plugin: String,
    out: CommandOut?,
): List<Cmd> =
    when (out) {
        is CommandOut.Prompt -> {
            listOf(Cmd.Submit(userTurn(state, sanitize(out.text))))
        }

        is CommandOut.Compact -> {
            listOf(Cmd.Submit(Submission.Compact(out.focus?.let(::sanitize))))
        }

        CommandOut.TogglePanel -> {
            state.pluginPanel = if (state.pluginPanel == plugin) null else plugin
            renderRequests(state, plugin)
        }

        CommandOut.OpenOverlay -> {
            state.modal = Modal.Plugin(plugin)
            renderRequests(state, plugin)
        }

        is CommandOut.Notice -> {
            val level = if (out.level == NoticeLevel.Warn) Level.WARN else Level.INFO
            said(state, level, sanitize(out.text))
        }

        CommandOut.OpenInspector -> {
            said(state, Level.INFO, "plugin $plugin: the inspector is desktop-only")
        }

        CommandOut.Nothing, null -> {
            emptyList()
        }
    }

/** `/<id>:<name> <args>` naming a declared plugin command; any other line is left to the slash commands. */
internal fun pluginCommand(
    state: State,
    line: String,
): CommandAction? {
    val rest = line.takeIf { it.startsWith("/") }?.drop(1)
    // A built-in wins even over a plugin command that lost its `<id>:` prefix; every declared name has one.
    val full =
        rest?.substringBefore(' ')?.takeIf { name ->
            COMMANDS.none { it.name == name } && state.pluginCommands.any { it.name == name }
        }
    val args = rest.orEmpty().substringAfter(' ', "").trim()
    return full?.let { CommandAction.PluginCommand(it.substringBefore(':'), it.substringAfter(':'), args) }
}
