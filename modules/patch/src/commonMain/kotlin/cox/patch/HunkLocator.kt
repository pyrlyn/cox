package cox.patch

/** Where a hunk's old lines sit in a file, or why they could not be placed. */
internal sealed interface Location {
    data class At(
        val index: Int,
    ) : Location

    /** [why] completes the sentence "hunk N ...". */
    data class Miss(
        val why: String,
    ) : Location
}

// The three normalisers, tried in order: exact, then ignoring trailing whitespace, then ignoring whitespace
// altogether. Every failure is the file having moved on since the model read it, so a stricter first miss would
// reject edits that are still unambiguous.
private val LEVELS: List<(String) -> String> =
    listOf(
        { it },
        { it.trimEnd() },
        { text -> text.filterNot { it.isWhitespace() } },
    )

// Finds the one place the old lines sit at or after `from`; `eof` anchors to the end of the file instead of searching.
internal class HunkLocator(
    private val lines: List<String>,
) {
    fun locate(
        old: List<String>,
        from: Int,
        eof: Boolean,
    ): Location =
        when {
            old.size > maxOf(0, lines.size - from) -> Location.Miss("is longer than the remaining file")
            eof -> locateAtEnd(old, from)
            else -> locateUnique(old, from)
        }

    // Two anchors, because splitting a file that ends with a newline leaves a trailing empty element the patch
    // author never wrote: prefer the last content line, fall back to the literal end for a file with no final
    // newline.
    private fun locateAtEnd(
        old: List<String>,
        from: Int,
    ): Location {
        val contentEnd = if (lines.lastOrNull()?.isEmpty() == true) lines.size - 1 else lines.size
        val at =
            listOf(contentEnd, lines.size)
                .map { it - old.size }
                .firstOrNull { it >= from && it >= 0 && LEVELS.any { norm -> windowEquals(old, it, norm) } }
        return if (at != null) Location.At(at) else Location.Miss("does not match the end of the file")
    }

    private fun locateUnique(
        old: List<String>,
        from: Int,
    ): Location =
        LEVELS.firstNotNullOfOrNull { norm ->
            val hits = (from..lines.size - old.size).filter { windowEquals(old, it, norm) }
            when (hits.size) {
                0 -> null
                1 -> Location.At(hits.single())
                else -> Location.Miss(ambiguity(hits))
            }
        } ?: Location.Miss("does not match the file; re-read it and rebuild the hunk")

    private fun ambiguity(hits: List<Int>): String =
        "matches ${hits.size} places (lines ${hits.joinToString(", ") { (it + 1).toString() }}); " +
            "add context to make it unique"

    private fun windowEquals(
        old: List<String>,
        at: Int,
        norm: (String) -> String,
    ): Boolean = old.indices.all { norm(lines[at + it]) == norm(old[it]) }
}
