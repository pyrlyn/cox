package cox.tools

// How the tools read a file as text. One reading, so a line number means the same thing in every tool.

/**
 * The lines of [text]. A final newline ends the last line instead of starting an empty one, and only a CRLF pair
 * loses its CR.
 */
public fun textLines(text: String): List<String> {
    val pieces = text.split('\n')
    val lastIsEmpty = pieces.last().isEmpty()
    return pieces.dropLast(1).map { it.removeSuffix("\r") } + (if (lastIsEmpty) emptyList() else listOf(pieces.last()))
}

/** How many leading bytes are searched for a NUL to call a file binary. */
private const val BINARY_SNIFF_BYTES = 8 * 1024

/** Whether [bytes] are no text that a tool or the repo map shows, by git's own test: a NUL near the start. */
internal fun looksBinary(bytes: ByteArray): Boolean =
    (0 until minOf(bytes.size, BINARY_SNIFF_BYTES)).any { bytes[it] == 0.toByte() }

/** These bytes as text, or `null` when they are not valid UTF-8: such a file is binary to every text tool. */
internal fun ByteArray.utf8OrNull(): String? =
    try {
        decodeToString(throwOnInvalidSequence = true)
    } catch (_: CharacterCodingException) {
        null
    }
