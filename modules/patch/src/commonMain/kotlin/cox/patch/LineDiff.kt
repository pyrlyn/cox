package cox.patch

import io.github.petertrr.diffutils.diff

// The line diff every unified diff in cox is cut from: a file tool's diff, Review's diff of a checkpoint against the
// file, and the hunk Review puts back. The library finds the edit script (Myers); the hunks are laid out here because
// the library prints no unified diff, in the layout the archive's diffs had: GNU hunk headers, three lines of context,
// the missing-newline marker.

/** Lines of context around a change. */
public const val DIFF_CONTEXT: Int = 3

/** Two changes this many equal lines apart or closer share a hunk: their contexts would touch. */
private const val MERGE_GAP = 2 * DIFF_CONTEXT

private const val NO_NEWLINE = "\\ No newline at end of file"

/** What a step of the edit script does to its line. */
public enum class LineTag(
    internal val sign: Char,
) {
    EQUAL(' '),
    DELETE('-'),
    INSERT('+'),
}

/** One line of the edit script and where it stands in the old and the new text (0-based); [text] keeps its end. */
public data class LineStep(
    public val tag: LineTag,
    public val old: Int,
    public val new: Int,
    public val text: String,
)

/** A run of changes with its context: one `@@` hunk. */
public data class LineHunk(
    public val steps: List<LineStep>,
) {
    /** The hunk as unified text: its header and one line per step, each ended by a newline. */
    public fun unified(): String =
        buildString {
            val oldLines = steps.count { it.tag != LineTag.INSERT }
            val newLines = steps.count { it.tag != LineTag.DELETE }
            append("@@ -").append(range(steps.first().old, oldLines))
            append(" +").append(range(steps.first().new, newLines)).append(" @@\n")
            for (step in steps) {
                append(step.tag.sign).append(step.text)
                if (!step.text.endsWith('\n')) append('\n').append(NO_NEWLINE).append('\n')
            }
        }
}

/**
 * The hunks of the change from [before] to [after]: every change with [DIFF_CONTEXT] equal lines around it, two
 * changes sharing a hunk when at most twice that many equal lines lie between them. Equal texts have none.
 */
public fun lineHunks(
    before: String,
    after: String,
): List<LineHunk> {
    val steps = script(linesWithEnds(before), linesWithEnds(after))
    val changed = steps.indices.filter { steps[it].tag != LineTag.EQUAL }
    if (changed.isEmpty()) return emptyList()
    val out = ArrayList<LineHunk>()
    var first = changed.first()
    var last = first

    fun cut() =
        LineHunk(steps.subList((first - DIFF_CONTEXT).coerceAtLeast(0), minOf(last + DIFF_CONTEXT + 1, steps.size)))
    for (index in changed.drop(1)) {
        if (index - last - 1 > MERGE_GAP) {
            out += cut()
            first = index
        }
        last = index
    }
    out += cut()
    return out
}

/** The lines of [text], each with its `\n` kept, so a last line without one differs from the same line with it. */
public fun linesWithEnds(text: String): List<String> {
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
): List<LineStep> {
    val steps = ArrayList<LineStep>()
    var o = 0
    var n = 0
    for (delta in diff(old, new).deltas.sortedBy { it.source.position }) {
        while (o < delta.source.position) steps += LineStep(LineTag.EQUAL, o, n++, old[o++])
        for (line in delta.source.lines) steps += LineStep(LineTag.DELETE, o++, n, line)
        for (line in delta.target.lines) steps += LineStep(LineTag.INSERT, o, n++, line)
    }
    while (o < old.size) steps += LineStep(LineTag.EQUAL, o, n++, old[o++])
    return steps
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
