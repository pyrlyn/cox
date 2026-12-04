package cox.render

import io.github.petertrr.diffutils.diff

/**
 * A pair with a longer line gets no word diff: its cost grows with the product of the lengths, and a minified line
 * would be noise word by word anyway.
 */
public const val WORD_DIFF_CAP: Int = 400

/**
 * One line of unified text: a content line knows its body's index and its line numbers; anything else (`@@`, file
 * markers, `index`, `\ No newline`) is printed whole.
 */
internal sealed interface DiffRow {
    data class Meta(
        val text: String,
    ) : DiffRow

    data class Body(
        val raw: String,
        val marker: String,
        val body: Int,
        val old: Int?,
        val new: Int?,
    ) : DiffRow {
        val kind: DiffLineKind
            get() =
                when (marker) {
                    "+" -> DiffLineKind.ADD
                    "-" -> DiffLineKind.DEL
                    else -> DiffLineKind.CONTEXT
                }
    }
}

/** The rows of [unified] and the bodies of its content lines, in order. */
internal fun parseDiff(unified: String): Pair<List<DiffRow>, List<String>> {
    val rows = mutableListOf<DiffRow>()
    val bodies = mutableListOf<String>()
    var old = 1
    var new = 1
    for (l in rustLines(unified)) {
        val start = if (l.startsWith("@@")) hunkStart(l) else null
        if (start != null) {
            old = start.first
            new = start.second
        }
        val isContent = !l.startsWith("+++") && !l.startsWith("---") && l.firstOrNull() in CONTENT
        if (!isContent) {
            rows += DiffRow.Meta(l)
            continue
        }
        val marker = l.substring(0, 1)
        val o = if (marker == "+") null else old
        val n = if (marker == "-") null else new
        if (o != null) old++
        if (n != null) new++
        rows += DiffRow.Body(l, marker, bodies.size, o, n)
        bodies += l.substring(1)
    }
    return rows to bodies
}

private val CONTENT = setOf('+', '-', ' ')

/** `@@ -a,b +c,d @@` gives `(a, c)`, the first old and new line numbers. */
private fun hunkStart(l: String): Pair<Int, Int>? {
    val parts = l.split(Regex("\\s+")).drop(1)

    fun number(
        part: String?,
        sign: Char,
    ) = part
        ?.takeIf { it.startsWith(sign) }
        ?.substring(1)
        ?.substringBefore(',')
        ?.toIntOrNull()
    val old = number(parts.getOrNull(0), '-') ?: return null
    return number(parts.getOrNull(1), '+')?.let { old to it }
}

/** A side-by-side row: a whole-width meta row, or the rows (indices into the row list) of the old and the new pane. */
internal sealed interface Aligned {
    data class Meta(
        val row: Int,
    ) : Aligned

    data class Pair(
        val left: Int?,
        val right: Int?,
    ) : Aligned
}

/**
 * Rows in pane order: a run of `-` lines and the `+` run right after it are zipped line by line, so the n-th removed
 * line faces the n-th added one; that pair is also what the word diff compares.
 */
internal fun align(rows: List<DiffRow>): List<Aligned> {
    fun marker(i: Int) = (rows.getOrNull(i) as? DiffRow.Body)?.marker
    val out = mutableListOf<Aligned>()
    var i = 0
    while (i < rows.size) {
        when (marker(i)) {
            null -> {
                out += Aligned.Meta(i++)
            }

            "-", "+" -> {
                val dels = generateSequence(i) { it + 1 }.takeWhile { marker(it) == "-" }.count()
                val adds = generateSequence(i + dels) { it + 1 }.takeWhile { marker(it) == "+" }.count()
                for (k in 0 until maxOf(dels, adds)) {
                    out += Aligned.Pair(if (k < dels) i + k else null, if (k < adds) i + dels + k else null)
                }
                i += dels + adds
            }

            else -> {
                out += Aligned.Pair(i, i++)
            }
        }
    }
    return out
}

/** A removed line facing an added one: their body indices and the words that changed, null past [WORD_DIFF_CAP]. */
internal data class Replaced(
    val old: Int,
    val new: Int,
    val words: Pair<List<WordRange>, List<WordRange>>?,
)

/** Every replaced pair [align] zipped, with its word diff. */
internal fun replaced(
    rows: List<DiffRow>,
    aligned: List<Aligned>,
    texts: List<String>,
): List<Replaced> =
    aligned.mapNotNull { a ->
        val pair = a as? Aligned.Pair ?: return@mapNotNull null
        val left = pair.left?.let { rows[it] as? DiffRow.Body } ?: return@mapNotNull null
        val right = pair.right?.takeIf { it != pair.left }?.let { rows[it] as? DiffRow.Body } ?: return@mapNotNull null
        val (o, n) = texts[left.body] to texts[right.body]
        val within = o.length <= WORD_DIFF_CAP && n.length <= WORD_DIFF_CAP
        Replaced(left.body, right.body, if (within) wordDiff(o, n) else null)
    }

private val WORDS = Regex("\\s+|\\S+")

/** Each side's changed words, runs of whitespace and of other characters as the units, adjacent ones merged. */
internal fun wordDiff(
    old: String,
    new: String,
): Pair<List<WordRange>, List<WordRange>> {
    val left = WORDS.findAll(old).map { it.value }.toList()
    val right = WORDS.findAll(new).map { it.value }.toList()
    val leftAt = offsets(left)
    val rightAt = offsets(right)
    val removed = mutableListOf<WordRange>()
    val added = mutableListOf<WordRange>()
    for (delta in diff(left, right).deltas.sortedBy { it.source.position }) {
        extend(removed, leftAt, delta.source.position, delta.source.size())
        extend(added, rightAt, delta.target.position, delta.target.size())
    }
    return removed to added
}

private fun offsets(tokens: List<String>): List<Int> = tokens.runningFold(0) { at, token -> at + token.length }

private fun extend(
    ranges: MutableList<WordRange>,
    at: List<Int>,
    position: Int,
    size: Int,
) {
    if (size == 0) return
    val range = WordRange(at[position], at[position + size])
    val last = ranges.lastOrNull()
    if (last != null &&
        last.end == range.start
    ) {
        ranges[ranges.lastIndex] = WordRange(last.start, range.end)
    } else {
        ranges += range
    }
}

/** [spans] cut at every edge of [words], so no span straddles one; an edge inside a surrogate pair is left uncut. */
internal fun cut(
    spans: StyledLine,
    words: List<WordRange>,
): StyledLine {
    val edges = ArrayDeque(words.flatMap { listOf(it.start, it.end) })
    val out = mutableListOf<StyledSpan>()
    var at = 0
    for (original in spans) {
        var span = original
        var start = at
        val end = at + span.text.length
        while (edges.isNotEmpty() && edges.first() < end) {
            val split = edges.removeFirst() - start
            if (split <= 0 || span.text[split - 1].isHighSurrogate()) continue
            out += span.copy(text = span.text.substring(0, split))
            span = span.copy(text = span.text.substring(split))
            start += split
        }
        at = end
        out += span
    }
    return out
}
