package cox.cli

internal const val EXIT_OK = 0

/** A command line cox cannot run, the exit code the archive's CLI used for usage errors. */
internal const val EXIT_USAGE = 2

internal const val USAGE =
    """Usage: cox [OPTIONS]

Options:
  -V, --version  Print the version
  -h, --help     Print this help"""

/**
 * Runs the `cox` command line and returns the process exit code.
 * Until the terminal UI exists, a bare `cox` prints the usage.
 */
internal fun runCli(
    arguments: List<String>,
    console: Console,
): Int {
    // One flag at most: anything after it is a mistake, not something to ignore silently.
    arguments.drop(1).firstOrNull()?.let { return usageError(it, console) }
    return when (val argument = arguments.firstOrNull()) {
        null, "-h", "--help" -> {
            console.out(USAGE)
            EXIT_OK
        }

        "-V", "--version" -> {
            console.out("cox $COX_VERSION")
            EXIT_OK
        }

        else -> {
            usageError(argument, console)
        }
    }
}

private fun usageError(
    argument: String,
    console: Console,
): Int {
    console.err("cox: unexpected argument '$argument'")
    console.err("Try 'cox --help'.")
    return EXIT_USAGE
}
