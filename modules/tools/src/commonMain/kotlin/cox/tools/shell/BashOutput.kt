package cox.tools.shell

import cox.sandbox.CommandRun
import cox.sandbox.Stop
import cox.sanitize.stripAnsi

/**
 * What Seatbelt, bubblewrap and Landlock denials look like from inside the shell. `Permission denied` also covers a
 * plain mode-bit refusal: that false positive costs one question, a miss would cost a silent failure.
 */
private val DENIAL_MARKERS: List<String> =
    listOf(
        "Operation not permitted",
        "Read-only file system",
        "Permission denied",
        "Could not resolve host",
        "Network is unreachable",
    )

private const val MAX_DENIAL_CHARS = 200

/** One chunk of terminal output as the model and the surface read it. */
internal fun plain(bytes: ByteArray): String = stripAnsi(bytes.decodeToString())

/** The whole output of [run] followed by the line that says how it ended. */
internal fun render(run: CommandRun): String {
    val ms = run.elapsed.inWholeMilliseconds
    val code = run.code
    val tail =
        when {
            run.stopped == Stop.TIMED_OUT -> "[timed out after ${ms}ms; killed]"
            code != null -> "[exit $code in ${ms}ms]"
            else -> "[exit unknown in ${ms}ms]"
        }
    val body = plain(run.raw)
    return if (body.isEmpty()) tail else "${body.trimEnd('\n')}\n$tail"
}

/** The first line of [text] that reads like a sandbox denial, cut to a length a prompt can show. */
internal fun denial(text: String): String? =
    text
        .lineSequence()
        .firstOrNull { line -> DENIAL_MARKERS.any(line::contains) }
        ?.trim()
        ?.let(::clipped)

// Cut between characters, never inside a surrogate pair.
private fun clipped(line: String): String {
    if (line.length <= MAX_DENIAL_CHARS) return line
    val end = if (line[MAX_DENIAL_CHARS - 1].isHighSurrogate()) MAX_DENIAL_CHARS - 1 else MAX_DENIAL_CHARS
    return line.substring(0, end)
}
