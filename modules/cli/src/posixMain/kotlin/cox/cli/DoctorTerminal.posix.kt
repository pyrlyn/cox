package cox.cli

import cox.config.LoadedConfig
import cox.render.shouldQueryBackground
import cox.session.CheckResult
import cox.tui.CapsProbe
import cox.tui.DoctorReport
import cox.tui.Queried
import cox.tui.TuiSettings
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.io.files.Path
import platform.posix.STDIN_FILENO
import platform.posix.STDOUT_FILENO
import platform.posix.isatty
import tessera.terminal.systemTerminal

private const val KEYBINDINGS = "keybindings"

@OptIn(ExperimentalForeignApi::class)
internal actual fun systemTty(): TtyProbe =
    TtyProbe { background ->
        if (isatty(STDIN_FILENO) == 0 || isatty(STDOUT_FILENO) == 0) {
            null
        } else {
            val terminal = systemTerminal()
            val queried = CapsProbe.query(terminal, background)
            val size = terminal.size()
            TtyFacts(size.width, size.height, queried.kittyKeyboard, queried.osc22, queried.dark)
        }
    }

/**
 * The archive's `check_terminal` details and `check_keybindings`: the probe a session makes (the background only
 * for `tui.theme = "auto"`, and never inside tmux), and the keymap a session would load from the same files.
 */
internal actual fun terminalUiRows(
    loaded: LoadedConfig,
    place: RunPlace,
): TerminalUiRows {
    val environment = place.host.environment
    val settings = TuiSettings.of(loaded.tree["tui"])
    val facts =
        place.host.devices.terminal.tty
            .probe(settings.theme == "auto" && shouldQueryBackground(environment::get))
    val queried = facts?.let { Queried(it.kittyKeyboard, it.osc22, it.dark) }
    val details = DoctorReport.terminal(environment::get, settings, queried, facts?.let { it.columns to it.rows })
    val (keymap, notices) = loadKeymap(place.home, userHome(environment))
    val problems = DoctorReport.keybindings(keymap, notices)
    val keys =
        if (problems.isEmpty()) {
            CheckResult.ok(KEYBINDINGS, "no conflicts")
        } else {
            CheckResult.warn(KEYBINDINGS, problems.joinToString("; "), "edit ${Path(place.home, "keybindings.toml")}")
        }
    return TerminalUiRows(details, keys)
}
