package cox.cli

import cli.Matches
import cox.config.LoadedConfig
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.io.files.Path
import platform.posix.STDIN_FILENO
import platform.posix.STDOUT_FILENO
import platform.posix.isatty
import tessera.terminal.systemTerminal

// Checked before a session opens, so `cox` in a pipe or a test costs nothing and says what to use instead.
private const val NO_TERMINAL = "the interactive terminal UI needs a terminal on stdin and stdout; use `cox run -p`"

@OptIn(ExperimentalForeignApi::class)
internal actual suspend fun interactive(
    matches: Matches,
    loaded: LoadedConfig,
    place: RunPlace,
): Int {
    if (isatty(STDIN_FILENO) == 0 || isatty(STDOUT_FILENO) == 0) return fail(NO_TERMINAL, place.host.console)
    return try {
        val resume = resumed(matches, place.home, Path(place.places().cwd))
        runTui(TuiStart(matches.value("prompt"), resume), loaded, place, systemTerminal())
    } catch (e: Refused) {
        fail(e.message.orEmpty(), place.host.console)
    }
}
