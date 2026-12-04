package cox.cli

import kotlinx.io.files.Path

internal const val EXIT_OK = 0

/** The command failed; what went wrong is on standard error. */
internal const val EXIT_FAILURE = 1

/** A command line cox cannot run, the exit code the archive's CLI used for usage errors. */
internal const val EXIT_USAGE = 2

internal const val USAGE =
    """Usage: cox [OPTIONS] [COMMAND]

Commands:
  stats  Print usage and cost from the ledger

Options:
  -V, --version  Print the version
  -h, --help     Print this help"""

/**
 * Runs the `cox` command line and returns the process exit code. [home] is the store's folder, asked for only by a
 * command that opens the store. Until the terminal UI exists, a bare `cox` prints the usage.
 */
internal suspend fun runCli(
    arguments: List<String>,
    console: Console,
    home: () -> Path,
): Int =
    when {
        arguments.firstOrNull() == "stats" -> runStats(arguments.drop(1), console, home)

        // One flag at most: anything after it is a mistake, not something to ignore silently.
        arguments.size > 1 -> usageError("unexpected argument '${arguments[1]}'", console)

        else -> flag(arguments.firstOrNull(), console)
    }

private fun flag(
    argument: String?,
    console: Console,
): Int =
    when (argument) {
        null, "-h", "--help" -> {
            console.out(USAGE)
            EXIT_OK
        }

        "-V", "--version" -> {
            console.out("cox $COX_VERSION")
            EXIT_OK
        }

        else -> {
            usageError("unexpected argument '$argument'", console)
        }
    }

internal fun usageError(
    message: String,
    console: Console,
): Int {
    console.err("cox: $message")
    console.err("Try 'cox --help'.")
    return EXIT_USAGE
}
