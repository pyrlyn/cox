package cox.cli

import cox.config.LoadedConfig
import cox.session.CheckResult

/** What the terminal in front of `cox doctor` answered: its size, and each probe answer, `null` where it was silent. */
internal class TtyFacts(
    val columns: Int,
    val rows: Int,
    val kittyKeyboard: Boolean?,
    val osc22: Boolean?,
    val dark: Boolean?,
)

/**
 * Asks the terminal on stdin and stdout what the UI's probe asks, and for its background when [background]; `null`
 * where there is no terminal. A test's [Devices] never has one, so no test touches a real tty.
 */
internal fun interface TtyProbe {
    fun probe(background: Boolean): TtyFacts?
}

/** The terminal UI's part of `cox doctor`: more details for the terminal row, and the keybindings row. */
internal class TerminalUiRows(
    val details: List<String>,
    val keybindings: CheckResult?,
)

/** The probe of the process's own terminal; nothing where the UI does not run. */
internal expect fun systemTty(): TtyProbe

/** The terminal UI's rows as a session would resolve them; none where the UI does not run (Windows). */
internal expect fun terminalUiRows(
    loaded: LoadedConfig,
    place: RunPlace,
): TerminalUiRows
