package cox.tools

import io.github.petertrr.diffutils.diff

// The diff a file tool shows beside its output, and the similarity the "closest lines" hints rank by. The library
// finds the edit script (Myers); the text is laid out here because the library prints no unified diff, and the
// layout is the one the archive's diffs had: GNU hunk headers, three lines of context, the missing-newline marker.

private const val CONTEXT = 3

/** Two changes this many equal lines apart or closer share a hunk: their contexts would touch. */
private const val MERGE_GAP = 2 * CONTEXT

/** A shared character counts once in each of the two strings. */
private const val SIDES = 2.0

private const val SURROGATE_PAIR = 2
private const val NO_NEWLINE = "\\ No newline at end of file"

private enum class Tag(
    val sign: Char,
) {
    EQUAL(' '),
    DELETE('-'),
    INSERT('+'),
}

/** One line of the edit script, with where it stands in the old and the new text (0-based). */
private class Step(
    val tag: Tag,
    val old: Int,
    val new: Int,
    val text: String,
)

/**
 * A unified diff from [before] to [after] with `---`/`+++` headers [from] and [to]. Equal texts give an empty string,
 * with no headers.
 */
internal fun unifiedDiff(
    before: String,
    after: String,
    from: String,
    to: String,
): String {
    val hunks = hunks(script(keepEnds(before), keepEnds(after)))
    if (hunks.isEmpty()) return ""
    return buildString {
        append("--- ").append(from).append('\n')
        append("+++ ").append(to).append('\n')
        for (hunk in hunks) appendHunk(hunk)
    }
}

/**
 * How alike two strings are, character by character: twice the characters the two share in order over their total
 * length, 1 for two empty strings.
 */
internal fun similarity(
    a: String,
    b: String,
): Double {
    val left = codePoints(a)
    val right = codePoints(b)
    val total = left.size + right.size
    if (total == 0) return 1.0
    val unmatched = diff(left, right).deltas.sumOf { it.source.lines.size }
    return SIDES * (left.size - unmatched) / total
}

private fun codePoints(text: String): List<String> {
    val out = ArrayList<String>(text.length)
    var i = 0
    while (i < text.length) {
        val width =
            if (text[i].isHighSurrogate() && i + 1 < text.length &&
                text[i + 1].isLowSurrogate()
            ) {
                SURROGATE_PAIR
            } else {
                1
            }
        out += text.substring(i, i + width)
        i += width
    }
    return out
}

/** The lines of [text], each with its `\n` kept, so a last line without one differs from the same line with it. */
private fun keepEnds(text: String): List<String> {
    val out = ArrayList<String>()
    var start = 0
    while (start < text.length) {
        val end = text.indexOf('\n', start).let { if (it < 0) text.length else it + 1 }
        out += text.substring(start, end)
        start = end
    }
    return out
}

private fun script(
    old: List<String>,
    new: List<String>,
): List<Step> {
    val steps = ArrayList<Step>()
    var o = 0
    var n = 0
    for (delta in diff(old, new).deltas.sortedBy { it.source.position }) {
        while (o < delta.source.position) steps += Step(Tag.EQUAL, o, n++, old[o++])
        for (line in delta.source.lines) steps += Step(Tag.DELETE, o++, n, line)
        for (line in delta.target.lines) steps += Step(Tag.INSERT, o, n++, line)
    }
    while (o < old.size) steps += Step(Tag.EQUAL, o, n++, old[o++])
    return steps
}

/**
 * The steps cut into hunks: every change with [CONTEXT] equal lines around it, two changes sharing a hunk when at
 * most twice that many equal lines lie between them.
 */
private fun hunks(steps: List<Step>): List<List<Step>> {
    val changed = steps.indices.filter { steps[it].tag != Tag.EQUAL }
    if (changed.isEmpty()) return emptyList()
    val out = ArrayList<List<Step>>()
    var first = changed.first()
    var last = first
    for (index in changed.drop(1)) {
        if (index - last - 1 > MERGE_GAP) {
            out += steps.subList((first - CONTEXT).coerceAtLeast(0), minOf(last + CONTEXT + 1, steps.size))
            first = index
        }
        last = index
    }
    out += steps.subList((first - CONTEXT).coerceAtLeast(0), minOf(last + CONTEXT + 1, steps.size))
    return out
}

private fun StringBuilder.appendHunk(hunk: List<Step>) {
    val oldLines = hunk.count { it.tag != Tag.INSERT }
    val newLines = hunk.count { it.tag != Tag.DELETE }
    append("@@ -").append(range(hunk.first().old, oldLines))
    append(" +").append(range(hunk.first().new, newLines)).append(" @@\n")
    for (step in hunk) {
        append(step.tag.sign).append(step.text)
        if (!step.text.endsWith('\n')) append('\n').append(NO_NEWLINE).append('\n')
    }
}

/** A GNU range: `start` alone for one line, `start,count` otherwise; an empty range names the line before it. */
private fun range(
    start: Int,
    count: Int,
): String =
    when (count) {
        1 -> "${start + 1}"
        0 -> "$start,0"
        else -> "${start + 1},$count"
    }
