package cox.tools

import cox.patch.lineHunks
import io.github.petertrr.diffutils.diff

// The diff a file tool shows beside its output, and the similarity the "closest lines" hints rank by. The hunks are
// `:patch`'s line diff, the one Review's diff and hunk revert cut too.

/** A shared character counts once in each of the two strings. */
private const val SIDES = 2.0

private const val SURROGATE_PAIR = 2

/**
 * A unified diff from [before] to [after] with `---`/`+++` headers [from] and [to]. Equal texts give an empty string,
 * with no headers.
 */
public fun unifiedDiff(
    before: String,
    after: String,
    from: String,
    to: String,
): String {
    val hunks = lineHunks(before, after)
    if (hunks.isEmpty()) return ""
    return buildString {
        append("--- ").append(from).append('\n')
        append("+++ ").append(to).append('\n')
        for (hunk in hunks) append(hunk.unified())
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
