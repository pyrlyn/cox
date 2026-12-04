package cox.render

import cox.patch.LineTag
import cox.patch.lineHunks
import cox.patch.linesWithEnds
import cox.protocol.Diff

/** One file's change, hunk by hunk, so a surface draws an edit without parsing unified text. */
public data class DiffModel(
    public val path: String,
    public val hunks: List<DiffHunk>,
    /** The digest of the new side's bytes when Review built the model from the file on disk; null for a tool's diff. */
    public val digest: String? = null,
)

/** An `@@` header and the lines under it; [index] is the hunk's place in its model, which [revertHunk] takes. */
public data class DiffHunk(
    public val header: String,
    public val lines: List<DiffLine>,
    public val index: Int,
)

/** What a line of a hunk does. */
public enum class DiffLineKind { CONTEXT, ADD, DEL }

/**
 * A changed stretch of a line's body, as UTF-16 offsets [start] until [end]. The archive counted UTF-8 bytes; a
 * Kotlin surface indexes strings by UTF-16 units.
 */
public data class WordRange(
    public val start: Int,
    public val end: Int,
)

/** One line of a hunk. */
public data class DiffLine(
    public val kind: DiffLineKind,
    /** The line's number before the edit; null for an added line. */
    public val old: Int?,
    /** The line's number after the edit; null for a removed line. */
    public val new: Int?,
    /** The body without its marker, highlighted by the file's name, cut at every edge of [words]. */
    public val spans: StyledLine,
    /** The words that changed when this line is one side of a replaced pair within [WORD_DIFF_CAP]; else empty. */
    public val words: List<WordRange> = emptyList(),
)

/** Why a hunk could not be put back. */
public class StaleHunkException : Exception("that hunk is no longer in the diff; review the file again")

/**
 * [diff] as hunks. Bodies are highlighted by the file's name in the dark theme, with the light theme's colour beside
 * each run, so a surface draws the one its appearance asks for; a file no grammar reads stays plain. File markers,
 * `index` and `\ No newline` lines are dropped: the surface draws the path.
 */
public fun diffModel(
    diff: Diff,
    highlighter: Highlighter,
): DiffModel {
    val (rows, texts) = parseDiff(diff.unified)
    val token = fileToken(diff.path)
    val spans =
        (token?.let { highlighted(it, texts, highlighter, SyntaxTheme.DARK, SyntaxTheme.LIGHT) } ?: emptyList())
            .let { lines -> texts.indices.map { i -> lines.getOrNull(i)?.ifEmpty { null } ?: plain(texts[i]) } }
    val words = arrayOfNulls<List<WordRange>>(texts.size)
    for (pair in replaced(rows, align(rows), texts)) {
        val (o, n) = pair.words ?: continue
        words[pair.old] = o
        words[pair.new] = n
    }
    val hunks = mutableListOf<DiffHunk>()
    for (row in rows) {
        when {
            row is DiffRow.Meta && row.text.startsWith("@@") -> {
                hunks += DiffHunk(row.text, emptyList(), hunks.size)
            }

            row is DiffRow.Body -> {
                if (hunks.isEmpty()) hunks += DiffHunk("", emptyList(), 0)
                val changed = words[row.body].orEmpty()
                val line = DiffLine(row.kind, row.old, row.new, cut(spans[row.body], changed), changed)
                hunks[hunks.lastIndex] = hunks.last().let { it.copy(lines = it.lines + line) }
            }
        }
    }
    return DiffModel(diff.path, hunks)
}

private fun plain(text: String): StyledLine = if (text.isEmpty()) emptyList() else listOf(StyledSpan(text))

/**
 * The change from [old] to [new] of the file at [path], for two texts no tool diffed, such as Review's checkpoint
 * copy and the file on disk. Hunk `i` of the model is the one [revertHunk]`(old, new, i)` puts back.
 */
public fun diffBetween(
    path: String,
    old: String,
    new: String,
    highlighter: Highlighter,
): DiffModel = diffModel(Diff(path, lineHunks(old, new).joinToString("") { it.unified() }), highlighter)

/**
 * [now] with hunk [index] of [diffBetween]`(before, now)` put back to [before], every other line kept as it is, line
 * endings included. Whether [now] is still the text Review diffed is the caller's check.
 *
 * @throws StaleHunkException when the diff has no hunk at [index]: the file changed since Review drew it.
 */
public fun revertHunk(
    before: String,
    now: String,
    index: Int,
): String {
    val hunk = lineHunks(before, now).getOrNull(index) ?: throw StaleHunkException()
    val changed = hunk.steps.filter { it.tag != LineTag.EQUAL }
    val first = changed.first()
    val last = changed.last()
    // Equal runs between a hunk's changes read alike on both sides, so the hunk's whole span on `now` is swapped
    // for its span on `before`.
    val oldEnd = last.old + if (last.tag == LineTag.DELETE) 1 else 0
    val newEnd = last.new + if (last.tag == LineTag.INSERT) 1 else 0
    val was = linesWithEnds(before)
    val current = linesWithEnds(now)
    return (current.subList(0, first.new) + was.subList(first.old, oldEnd) + current.subList(newEnd, current.size))
        .joinToString("")
}
