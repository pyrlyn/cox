package cox.tools

import cox.protocol.ToolError
import cox.protocol.ToolException
import cox.protocol.denied

/** How many of the most similar lines a missed `old` is answered with. */
private const val CLOSEST_LINES = 3

/**
 * Replaces [old] with [new] in [content], whose line ends are already `\n`, in this order:
 *
 * 1. Exact text. One match is replaced; several are [ToolError.Ambiguous] with their line numbers, unless
 *    [replaceAll], which replaces every one.
 * 2. With no exact match at all, windows of whole lines that equal the lines of [old] once both sides have runs of
 *    spaces and tabs collapsed and their ends trimmed. The same rule for one, several, or [replaceAll].
 * 3. Still nothing: a `Denied` naming the lines most like [old], so the model has something to correct against.
 */
internal fun replaceText(
    content: String,
    old: String,
    new: String,
    replaceAll: Boolean,
): String {
    val exact = occurrences(content, old)
    return when {
        exact.isEmpty() -> replaceLines(content, old, new, replaceAll)
        replaceAll -> content.replace(old, new)
        exact.size == 1 -> content.replaceFirst(old, new)
        else -> throw ToolException(ToolError.Ambiguous(exact.map { lineOf(content, it).toString() }))
    }
}

// Where `old` starts, without overlaps; an empty `old` is found at every position, as a substring search finds it.
private fun occurrences(
    content: String,
    old: String,
): List<Int> {
    if (old.isEmpty()) return (0..content.length).toList()
    val out = ArrayList<Int>()
    var at = content.indexOf(old)
    while (at >= 0) {
        out += at
        at = content.indexOf(old, at + old.length)
    }
    return out
}

private fun lineOf(
    content: String,
    index: Int,
): Int = content.substring(0, index).count { it == '\n' } + 1

private fun replaceLines(
    content: String,
    old: String,
    new: String,
    replaceAll: Boolean,
): String {
    val lines = content.split('\n')
    val count = old.split('\n').size
    val starts = windows(lines, old)
    when {
        starts.isEmpty() -> throw notFound(lines, old)
        !replaceAll && starts.size > 1 -> throw ToolException(ToolError.Ambiguous(starts.map { "${it + 1}" }))
    }
    // Windows overlap when lines normalise alike (three `A` lines hold a two-line `old` at 0 and at 1). A window that
    // starts inside the one kept before it is dropped: its lines are already replaced.
    val targets =
        if (replaceAll) {
            starts.fold(ArrayList<Int>()) { kept, start ->
                if (kept.isEmpty() || start >= kept.last() + count) kept += start
                kept
            }
        } else {
            listOf(starts.first())
        }
    // Right to left, so a splice never moves the offsets of one still to come.
    val out = StringBuilder(content)
    for (start in targets.asReversed()) {
        val from = lines.subList(0, start).sumOf { it.length + 1 }
        val to = from + lines.subList(start, start + count).sumOf { it.length } + (count - 1)
        out.setRange(from, to, new)
    }
    return out.toString()
}

/** The 0-based first lines of every window of [lines] that equals the lines of [old] once both are normalised. */
private fun windows(
    lines: List<String>,
    old: String,
): List<Int> {
    val wanted = old.split('\n').map(::normalizeLine)
    if (wanted.size > lines.size) return emptyList()
    val normalized = lines.map(::normalizeLine)
    return (0..lines.size - wanted.size).filter { normalized.subList(it, it + wanted.size) == wanted }
}

/**
 * Runs of spaces and tabs become one space and the end of the line is trimmed: `"  foo\t bar  "` and `"\tfoo bar"`
 * read the same. Leading indentation still counts, as one space.
 */
private fun normalizeLine(line: String): String {
    val out = StringBuilder(line.length)
    var lastWasSpace = false
    for (char in line) {
        val space = char == ' ' || char == '\t'
        if (!space) {
            out.append(char)
        } else if (!lastWasSpace) {
            out.append(' ')
        }
        lastWasSpace = space
    }
    return out.trimEnd { it.isUnicodeSpace() }.toString()
}

private fun notFound(
    lines: List<String>,
    old: String,
): ToolException {
    val closest =
        lines
            .mapIndexed { index, line -> Triple(similarity(old, line), index + 1, line) }
            .sortedByDescending { it.first }
            .take(CLOSEST_LINES)
            .joinToString("\n") { (_, n, line) -> "$n: $line" }
    return denied("old_string not found. Closest lines:\n$closest")
}
