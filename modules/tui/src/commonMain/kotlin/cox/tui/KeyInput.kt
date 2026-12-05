package cox.tui

import cox.protocol.Level
import cox.protocol.Submission

/**
 * A key, in the archive's order: the key after the plugin leader first (it goes to the plugins and nowhere else),
 * then `Ctrl+C` (it interrupts a turn, or quits on a second press), then `Tab`'s completion, then the keymap, then the
 * open modal, and last the composer.
 */
internal fun onKey(
    state: State,
    key: Key,
): List<Cmd> {
    if (state.pluginLeader) return pluginKey(state, key)
    val ctrlC = key.ctrl && key.char == "c"
    if (!ctrlC) state.ctrlCArmed = false
    return when {
        ctrlC -> {
            ctrlC(state)
        }

        key.ctrl && key.char == "e" && themePickerOpen(state) -> {
            themeEdit(state)
        }

        key.code == KeyCode.Named.Tab && state.modal == null && (openShellPicker(state) || complete(state)) -> {
            emptyList()
        }

        else -> {
            bound(state, key) ?: unbound(state, key)
        }
    }
}

/** `<leader> <key>`: the plugin key it names, or nothing at all. */
private fun pluginKey(
    state: State,
    key: Key,
): List<Cmd> {
    state.pluginLeader = false
    val (plugin, name) = state.keymap.resolvePluginKey(key) ?: return emptyList()
    return listOf(Cmd.Plugin(PluginRequest.Key(plugin, name)))
}

private fun ctrlC(state: State): List<Cmd> =
    when {
        state.status.busy -> listOf(Cmd.Submit(Submission.Interrupt))
        state.ctrlCArmed -> listOf(Cmd.Quit)
        else -> emptyList<Cmd>().also { state.ctrlCArmed = true }
    }

/** A keymap action; `null` leaves the key to the modal or the composer. */
private fun bound(
    state: State,
    key: Key,
): List<Cmd>? {
    val base = if (state.status.busy) KeyContext.Running else KeyContext.Idle
    return state.keymap.resolve(key, base)?.let { runAction(state, it, key) }
}

private fun unbound(
    state: State,
    key: Key,
): List<Cmd> {
    val open = state.modal ?: return composerKey(state, key)
    state.modal = null
    return modalKey(state, open, key)
}

/**
 * `Tab` on an `@` or `/` token, when [openShellPicker] had no `git` line to complete, opens the picker typing its
 * sigil would have, the query already typed.
 */
private fun complete(state: State): Boolean {
    val token = state.composer.takeToken() ?: return false
    val picker =
        when (token.sigil) {
            '@' -> Picker(PickerKind.Files, atCandidates(state))
            else -> Picker(PickerKind.Commands, state.commands)
        }
    state.modal = Modal.Choose(picker.withQuery(token.query))
    return true
}

/** What the `@` picker lists: the agents `@name task` dispatches, then the workspace's files. */
internal fun atCandidates(state: State): List<String> = state.agentNames + state.files

/** A key with no modal open; an `Enter` no binding claimed is a newline, not the composer's own submit. */
private fun composerKey(
    state: State,
    key: Key,
): List<Cmd> {
    val escIdleEmpty = key.code == KeyCode.Named.Esc && !state.status.busy && state.composer.isEmpty
    val handled =
        if (escIdleEmpty) {
            escape(state)
        } else {
            state.escArmed = null
            null
        }
    val pressed = if (key.code == KeyCode.Named.Enter) Key.of(KeyCode.Named.Enter, Modifier.Shift) else key
    return handled ?: compose(state, pressed)
}

/**
 * An idle `Esc` on an empty composer: it stops a running `/loop` first, so a loop is always one `Esc` away; a
 * second one soon after opens the rewind timeline. A lone one still reaches the composer, for vim.
 */
private fun escape(state: State): List<Cmd>? {
    if (state.activeLoop != null) {
        state.activeLoop = null
        notice(state, Level.INFO, "loop stopped")
        return emptyList()
    }
    val armed = state.escArmed
    state.escArmed = state.tick
    return if (armed != null && state.tick - armed <= State.ESC_ESC_TICKS) {
        state.escArmed = null
        openRewind(state)
    } else {
        null
    }
}
