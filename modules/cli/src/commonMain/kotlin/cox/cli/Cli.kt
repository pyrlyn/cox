package cox.cli

internal const val EXIT_OK = 0

/** The command failed; what went wrong is on standard error. */
internal const val EXIT_FAILURE = 1

/** An error as the archive's `anyhow` main printed one: `Error: <message>` on standard error, and exit code 1. */
internal fun fail(
    message: String,
    console: Console,
): Int {
    console.err("Error: $message")
    return EXIT_FAILURE
}
