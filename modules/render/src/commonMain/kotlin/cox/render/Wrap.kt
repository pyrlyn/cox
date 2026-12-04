package cox.render

import cox.sanitize.DisplayWidth

/**
 * Word-wraps styled lines to [width] columns by display width, keeping each span's style; a continuation row repeats
 * the line's leading indent so a wrapped list item stays under its marker. A word wider than a row is split between
 * characters rather than overflowing. A line's own style moves onto its spans, since the rebuilt lines are plain.
 */
public fun wrap(
    lines: List<Line>,
    width: Int,
    columns: DisplayWidth,
): List<Line> {
    val room = width.coerceAtLeast(1)
    return lines.flatMap { Wrapper(it, room, columns).rows() }
}

private class Wrapper(
    private val line: Line,
    private val width: Int,
    private val columns: DisplayWidth,
) {
    private val indent =
        line.spans
            .firstOrNull()
            ?.text
            ?.takeWhile { it == ' ' }
            .orEmpty()
            .let { if (columns.of(it) >= width) "" else it }
    private val out = mutableListOf<Line>()
    private var row = mutableListOf<Span>()
    private var col = 0

    fun rows(): List<Line> {
        for (span in line.spans) {
            val piece = span.copy(style = line.style.patch(span.style))
            for (word in splitAfterSpaces(span.text)) word(piece, word)
        }
        out += Line(row)
        return out
    }

    private fun word(
        span: Span,
        word: String,
    ) {
        if (col > 0 && col + columns.of(word.trimEnd()) > width) breakRow()
        var rest = word
        while (columns.of(rest) > width - col) {
            val take = fitting(rest, width - col)
            if (take == 0) break
            row += span.copy(text = rest.substring(0, take))
            breakRow()
            rest = rest.substring(take)
        }
        col += columns.of(rest)
        row += span.copy(text = rest)
    }

    private fun breakRow() {
        out += Line(row)
        row = mutableListOf()
        if (indent.isNotEmpty()) row += Span(indent)
        col = columns.of(indent)
    }

    /** How many UTF-16 units of [text]'s start fit in [room] columns. */
    private fun fitting(
        text: String,
        room: Int,
    ): Int {
        var used = 0
        var take = 0
        for (point in text.codePointTexts()) {
            used += columns.of(point)
            if (used > room) break
            take += point.length
        }
        return take
    }
}

/** [text] cut after every space, each piece keeping its space, as Rust's `split_inclusive(' ')` cuts it. */
private fun splitAfterSpaces(text: String): List<String> {
    val out = mutableListOf<String>()
    var start = 0
    for (i in text.indices) {
        if (text[i] == ' ') {
            out += text.substring(start, i + 1)
            start = i + 1
        }
    }
    if (start < text.length) out += text.substring(start)
    return out
}
