package cox.render

/** Prints the rows of one diff, stacked or as a side-by-side pair, from their parse and their body spans. */
internal class DiffPrinter(
    private val rows: List<DiffRow>,
    private val bodies: List<List<Span>?>,
    private val look: Look,
) {
    private val gutter = Style(fg = look.colors.dim)
    private val digits =
        rows.filterIsInstance<DiffRow.Body>().maxOfOrNull { maxOf(it.old ?: 0, it.new ?: 0) }.let {
            (
                it
                    ?: 0
            ).toString().length
        }

    fun stacked(row: DiffRow): Line =
        when (row) {
            is DiffRow.Meta -> Line.styled("  ${row.text}", diffLineStyle(row.text, look))
            is DiffRow.Body -> Line(body("  ", row))
        }

    fun side(
        aligned: Aligned,
        layout: DiffLayout.Side,
    ): Line =
        when (aligned) {
            is Aligned.Meta -> {
                val text = (rows[aligned.row] as? DiffRow.Meta)?.text.orEmpty()
                val width = layout.left + layout.right + 1
                Line(
                    listOf(Span("  ")) +
                        fit(listOf(Span(text, diffLineStyle(text, look))), width, look.glyphs.ellipsis, look.columns),
                )
            }

            is Aligned.Pair -> {
                Line(
                    listOf(Span("  ")) + pane(aligned.left, true, layout.left) + Span("│", gutter) +
                        pane(aligned.right, false, layout.right),
                )
            }
        }

    /** A content line: [indent] and its marker in the line colour, then its body, or all of it in the line colour. */
    private fun body(
        indent: String,
        row: DiffRow.Body,
    ): List<Span> {
        val style = diffLineStyle(row.raw, look)
        val spans = bodies[row.body] ?: return listOf(Span(indent + row.raw, style))
        return listOf(Span(indent + row.marker, style)) + spans
    }

    /** One pane: `  12 +body…`, exactly [width] columns, blank when the row is absent. */
    private fun pane(
        index: Int?,
        oldSide: Boolean,
        width: Int,
    ): List<Span> {
        val row = index?.let { rows[it] as? DiffRow.Body } ?: return listOf(Span(" ".repeat(width)))
        val number = (if (oldSide) row.old else row.new)?.toString().orEmpty()
        val spans = listOf(Span(number.padStart(digits) + " ", gutter)) + body("", row)
        return fit(spans, width, look.glyphs.ellipsis, look.columns)
    }
}
