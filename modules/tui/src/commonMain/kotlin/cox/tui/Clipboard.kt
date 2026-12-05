package cox.tui

import cox.protocol.Level

/** The clipboard keys, and the keys claimed for slices still to come. */
internal fun copyAction(
    state: State,
    action: KeyAction,
): List<Cmd>? =
    when (action) {
        // Nothing to copy leaves the key to the composer.
        KeyAction.Copy -> state.transcript.lastOrNull()?.let { copyText(state, it.text) }

        KeyAction.CopyAll -> state.transcript.takeIf { it.isNotEmpty() }?.let { cells -> copyAll(state, cells) }

        // The next key goes to the plugins, whatever it is.
        KeyAction.PluginLeader -> emptyList<Cmd>().also { state.pluginLeader = true }

        // Push-to-talk comes with voice (K10); its key is claimed already.
        KeyAction.Voice -> emptyList()

        else -> null
    }

private fun copyAll(
    state: State,
    cells: List<Cell>,
): List<Cmd> = copyText(state, cells.joinToString("\n\n") { it.text })

/** OSC 52 where the terminal draws it; elsewhere the escape would print as text, so a notice says why not. */
private fun copyText(
    state: State,
    text: String,
): List<Cmd> {
    if (state.caps.osc52) return listOf(Cmd.Copy(text))
    notice(state, Level.INFO, "clipboard: terminal does not support OSC 52")
    return emptyList()
}
