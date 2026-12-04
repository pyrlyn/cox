package cox.render

import cox.sanitize.DisplayWidth

/** Columns between two table columns. */
private const val COLUMN_GAP = 2

/** How many rule glyphs a thematic break prints. */
private const val RULE_GLYPHS = 3

/**
 * [text] parsed into a [StyledDoc]: code blocks highlighted by [highlighter] in [syntax], list bullets from [glyphs].
 * An open fence while a reply is still streaming is already a code block.
 */
public fun parseMarkdown(
    text: String,
    glyphs: Glyphs,
    highlighter: Highlighter,
    syntax: SyntaxTheme,
): StyledDoc {
    val doc = DocBuilder(glyphs)
    val renderer = MarkdownRenderer(doc) { lang, rows -> highlightRuns(lang, rows, highlighter, syntax) }
    markdownEvents(text, renderer::event)
    doc.flush()
    return StyledDoc(doc.blocks.toList())
}

/**
 * [text] as terminal lines, unwrapped: a blank line between blocks, tables laid out for [Look.width], and no blank
 * line at the end, so a streaming reply never shows a gap under its last paragraph.
 */
public fun renderMarkdown(
    text: String,
    look: Look,
): List<Line> {
    val out = mutableListOf<Line>()
    for (block in parseMarkdown(text, look.glyphs, look.highlighter, look.syntax).blocks) {
        when (block) {
            is Block.Text -> {
                block.lines.forEachIndexed { i, line ->
                    out += toLine(prefixed(line, if (i == 0) block.kind else TextKind.Paragraph, look.glyphs))
                }
            }

            is Block.Code -> {
                block.lines.mapTo(out, ::toLine)
            }

            is Block.Table -> {
                out += tableLines(block.rows, look.glyphs, look.width, look.columns)
            }

            Block.Rule -> {
                out += Line.styled(look.glyphs.rule.repeat(RULE_GLYPHS), Style.DIM)
            }
        }
        out += Line.EMPTY
    }
    while (out.lastOrNull()?.spans?.isEmpty() == true) out.removeLast()
    return out
}

/** [rows] highlighted as [token] (a language or a file's [fileToken]) as terminal lines. */
public fun highlightLines(
    token: String,
    rows: List<String>,
    look: Look,
): List<Line> = highlightRuns(token, rows, look.highlighter, look.syntax).map(::toLine)

/**
 * A line as a terminal prints it: its quote bars, then its item's indent and marker or, on a heading's first line,
 * its `#` run, then its runs. A GUI draws these itself.
 */
private fun prefixed(
    line: TextLine,
    kind: TextKind,
    glyphs: Glyphs,
): StyledLine {
    val out = mutableListOf<StyledSpan>()
    if (line.quote > 0) out += StyledSpan("${glyphs.quote} ".repeat(line.quote), token = StyleToken.DIM)
    if (line.marker.isNotEmpty()) out += StyledSpan("  ".repeat(line.depth) + line.marker + " ")
    if (kind is TextKind.Heading) out += StyledSpan("#".repeat(kind.level) + " ", bold = true)
    return out + line.spans
}

/** Markdown uses three roles, each keeping the terminal look it had before the styled document existed. */
private fun toSpan(s: StyledSpan): Span {
    var style =
        when (s.token) {
            StyleToken.DIM -> Style.DIM
            StyleToken.ACCENT -> Style(fg = AnsiColor.CYAN)
            else -> Style.PLAIN
        }
    s.rgb?.let { style = style.fg(it) }
    if (s.bold) style = style.with(Modifier.BOLD)
    if (s.italic) style = style.with(Modifier.ITALIC)
    if (s.strike) style = style.with(Modifier.CROSSED_OUT)
    if (s.underline) style = style.with(Modifier.UNDERLINED)
    val span = Span(s.text, style)
    return if (s.link != null) span.marked() else span
}

private fun toLine(line: StyledLine): Line = Line(line.map(::toSpan))

/**
 * Columns padded to their widest cell, the header bold over a rule; wider than [width], `Header: value` records
 * instead, since a wrapped table row no longer lines up with anything.
 */
internal fun tableLines(
    rows: List<List<String>>,
    glyphs: Glyphs,
    width: Int,
    columns: DisplayWidth,
): List<Line> {
    val count = rows.maxOfOrNull { it.size } ?: 0
    val widths = (0 until count).map { c -> rows.maxOf { r -> r.getOrNull(c)?.let(columns::of) ?: 0 } }
    val natural = widths.sum() + COLUMN_GAP * (count - 1).coerceAtLeast(0)
    if (rows.size > 1 && natural > width) return recordLines(rows.first(), rows.drop(1))

    fun format(row: List<String>) =
        (0 until count)
            .joinToString(" ".repeat(COLUMN_GAP)) { c ->
                val s = row.getOrNull(c).orEmpty()
                s + " ".repeat((widths[c] - columns.of(s)).coerceAtLeast(0))
            }.trimEnd()
    // Repeated to the column width, not past it: an overridden rule glyph may be two columns wide.
    val rule =
        widths.joinToString(" ".repeat(COLUMN_GAP)) {
            glyphs.rule.repeat(it / columns.of(glyphs.rule).coerceAtLeast(1))
        }
    return rows.flatMapIndexed { i, row ->
        if (i ==
            0
        ) {
            listOf(Line.styled(format(row), Style.BOLD), Line.styled(rule, Style.DIM))
        } else {
            listOf(Line.raw(format(row)))
        }
    }
}

/** Each row as one `Header: value` line per column, a blank line between rows. */
private fun recordLines(
    head: List<String>,
    body: List<List<String>>,
): List<Line> =
    body.flatMapIndexed { i, row ->
        val records =
            row.mapIndexed {
                c,
                value,
                ->
                Line(listOf(Span(head.getOrElse(c) { "" } + ":", Style.BOLD), Span(" $value")))
            }
        if (i > 0) listOf(Line.EMPTY) + records else records
    }
