package cox.pluginhost

import cox.pluginapi.CapabilityLines
import cox.pluginapi.CommandDecl
import cox.pluginapi.CommandIn
import cox.pluginapi.CommandOut
import cox.pluginapi.KeyDecl
import cox.pluginapi.RenderIn
import cox.pluginapi.RenderItemIn
import cox.pluginapi.Slot
import cox.pluginapi.Widget
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.concurrent.Volatile
import kotlin.time.Duration

/**
 * What one started plugin may put on the terminal, its grant applied (the archive's `granted_status`,
 * `granted_commands`, `granted_keys` and `granted_renderers`): what is not granted is not declared at all.
 */
public data class UiDeclare(
    val plugin: String,
    /** Status segments, the panel and the overlay, in the order the plugin declared them. */
    val slots: List<Slot>,
    val commands: List<CommandDecl>,
    val keys: List<KeyDecl>,
    /** `cox_render_item` targets: `tool:<name>` or `item:assistant_message`. */
    val renderers: List<String>,
)

/**
 * Where a plugin's "draw my slots again" goes, `Effects.redraw` and `cox_redraw` alike, by plugin id. Bound once a
 * surface draws plugin UI; a mark before that has nothing to redraw and is dropped. Marked from a plugin's worker or
 * the event tap, so it must not block.
 */
public class Redraws {
    @Volatile
    private var sink: ((String) -> Unit)? = null

    /** Sends every later mark to [sink]; `null` drops them again. */
    public fun bind(sink: ((String) -> Unit)?) {
        this.sink = sink
    }

    public fun mark(plugin: String) {
        sink?.invoke(plugin)
    }
}

/**
 * The session's side of plugin UI (the archive's `cox-session/src/plugin_ui.rs`): `cox_render`, `cox_command`,
 * `cox_key` and `cox_render_item` on each plugin's control lane. A render's 20 ms deadline is gas, so a slow guest
 * runs out instead of holding a frame. Every failure (a timeout, a trap, a missing export, an unknown or removed
 * plugin) answers `null`, which the surface reads as a miss: the UI fails open and never waits on a plugin.
 */
public class PluginUi internal constructor(
    plugins: List<LivePlugin>,
) {
    private val byId = plugins.associateBy { it.id }

    /** What each started plugin may show, in plugin order; a plugin with nothing to show is left out. */
    public fun declares(): List<UiDeclare> =
        byId.values.mapNotNull { plugin ->
            val declare =
                UiDeclare(
                    plugin.id,
                    grantedSlots(plugin),
                    if (UI_COMMANDS in plugin.granted) plugin.init?.commands.orEmpty() else emptyList(),
                    if (TERMINAL_KEYS in plugin.granted) plugin.init?.keys.orEmpty() else emptyList(),
                    grantedRenderers(plugin),
                )
            val empty = declare.run { slots.isEmpty() && commands.isEmpty() && keys.isEmpty() && renderers.isEmpty() }
            declare.takeUnless { empty }
        }

    /** [plugin]'s `cox_render` of [input]; `null` is a miss. */
    public suspend fun render(
        plugin: String,
        input: RenderIn,
    ): Widget? = call(plugin, RENDER, input, Deadlines.RENDER)

    /** [plugin]'s `cox_command` for `/<plugin>:<name> <args>`. */
    public suspend fun command(
        plugin: String,
        name: String,
        args: String,
    ): CommandOut? = call(plugin, COMMAND, CommandIn(name, args), Deadlines.COMMAND)

    /** [plugin]'s `cox_key` for its leader key [name]; a key has no arguments. */
    public suspend fun key(
        plugin: String,
        name: String,
    ): CommandOut? = call(plugin, KEY, CommandIn(name), Deadlines.COMMAND)

    /** [plugin]'s `cox_render_item` of a finished cell; `null` keeps the built-in look. */
    public suspend fun renderItem(
        plugin: String,
        input: RenderItemIn,
    ): Widget? = call(plugin, RENDER_ITEM, input, Deadlines.RENDER)

    /**
     * Marks [plugin] removed (`/plugin remove`): its frozen tools answer "plugin removed" and this service stops
     * calling it. Unknown ids are ignored.
     */
    public fun stop(plugin: String) {
        byId[plugin]?.host?.stop()
    }

    private suspend fun <I, O> call(
        plugin: String,
        export: PluginExport<I, O?>,
        input: I,
        deadline: Duration,
    ): O? {
        val live = byId[plugin]?.takeUnless { it.host.isStopped() } ?: return null
        return try {
            live.host.call(Lane.CONTROL, export, input, deadline)
        } catch (_: PluginError) {
            // A miss: the surface keeps its last good render, and the UI never waits on a plugin.
            null
        }
    }

    private companion object {
        const val UI_COMMANDS = "ui.commands"
        const val TERMINAL_KEYS = "terminal.keys"
        const val RENDER_TARGET = "ui.render"
        const val TOOL_TARGET = "tool:"

        val RENDER = PluginExport("cox_render", RenderIn.serializer(), Widget.serializer().nullable)
        val RENDER_ITEM = PluginExport("cox_render_item", RenderItemIn.serializer(), Widget.serializer().nullable)
        val COMMAND = PluginExport("cox_command", CommandIn.serializer(), CommandOut.serializer().nullable)
        val KEY = PluginExport("cox_key", CommandIn.serializer(), CommandOut.serializer().nullable)

        /** The line each terminal slot needs; a desktop slot is never shown here. */
        fun slotLine(slot: Slot): String? =
            when (slot) {
                Slot.StatusLeft, Slot.StatusRight -> "ui.status"
                Slot.Panel -> "ui.panel"
                Slot.Overlay -> "ui.overlay"
                Slot.DesktopInspector -> null
            }

        fun grantedSlots(plugin: LivePlugin): List<Slot> {
            val init = plugin.init ?: return emptyList()
            return (init.status + init.panels).distinct().filter { slot -> slotLine(slot) in plugin.granted }
        }

        // A target needs its own `ui.render:<target>` line, except a `tool:` target naming one of the plugin's own
        // granted tools, which only it can ever produce.
        fun grantedRenderers(plugin: LivePlugin): List<String> {
            val init = plugin.init ?: return emptyList()
            val targets = CapabilityLines.items(RENDER_TARGET, plugin.granted).toSet()
            val own =
                init.tools
                    .mapNotNull { ((it as? JsonObject)?.get("name") as? JsonPrimitive)?.content }
                    .filter { "${WasmTool.GRANT_PREFIX}$it" in plugin.granted }
                    .map { TOOL_TARGET + WasmTool.qualified(plugin.id, it) }
                    .toSet()
            return init.renderers.filter { it in targets || it in own }
        }
    }
}

/** The UI service over the plugins that started. */
public fun LivePlugins.ui(): PluginUi = PluginUi(started)
