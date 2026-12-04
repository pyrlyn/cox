package cox.render

// A styled document written back as Markdown. A streamed reply arrives as blocks, not source, so copying it goes
// through this one writer.

private const val MIN_FENCE = 3

/** [block] as Markdown; null for a table without rows, which has nothing to write. */
public fun markdownOf(block: Block): String? =
    when (block) {
        is Block.Text -> block.lines.mapIndexed { i, line -> textLine(line, block.kind, i == 0) }.joinToString("\n")
        is Block.Code -> fence(block.lang, block.lines.joinToString("\n") { line -> line.joinToString("") { it.text } })
        is Block.Table -> table(block.rows)
        Block.Rule -> "---"
    }

private fun table(rows: List<List<String>>): String? {
    val head = rows.firstOrNull() ?: return null

    fun row(cells: List<String>) = cells.joinToString(" | ", "| ", " |")
    return (listOf(row(head), row(List(head.size) { "---" })) + rows.drop(1).map(::row)).joinToString("\n")
}

/**
 * A text line: its quotes as `>`, then an item's indent and number or `-`, or a heading's `#` run on its first line;
 * a list line that continues an item is indented under it.
 */
private fun textLine(
    line: TextLine,
    kind: TextKind,
    first: Boolean,
): String {
    val head = StringBuilder("> ".repeat(line.quote))
    when {
        line.marker.isNotEmpty() -> {
            val number = line.marker.first().isDigit()
            head.append("  ".repeat(line.depth)).append(if (number) line.marker else "-").append(' ')
        }

        kind == TextKind.List -> {
            head.append("  ".repeat(line.depth + 1))
        }

        kind is TextKind.Heading && first -> {
            head.append("#".repeat(kind.level)).append(' ')
        }
    }
    // A heading is bold by its level, so its runs' bold marks would only double it.
    val boldMarks = kind !is TextKind.Heading
    return head.toString() + line.spans.joinToString("") { span(it, boldMarks) }
}

/** A run with its bold, italic and strike marks; whitespace stays bare because a mark around it would not parse. */
private fun span(
    span: StyledSpan,
    boldMarks: Boolean,
): String {
    if (span.text.all(Char::isWhitespace)) return span.text
    var text = span.text
    if (span.bold && boldMarks) text = "**$text**"
    if (span.italic) text = "_${text}_"
    if (span.strike) text = "~~$text~~"
    return text
}

/** [body] fenced as [lang], the fence longer than any backtick run inside so the body cannot close it early. */
private fun fence(
    lang: String,
    body: String,
): String {
    var longest = 0
    var run = 0
    for (c in body) {
        run = if (c == '`') run + 1 else 0
        longest = maxOf(longest, run)
    }
    val ticks = "`".repeat(maxOf(longest + 1, MIN_FENCE))
    return "$ticks$lang\n$body\n$ticks"
}
