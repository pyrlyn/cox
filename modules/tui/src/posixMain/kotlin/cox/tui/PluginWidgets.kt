package cox.tui

import cox.pluginapi.StyleToken
import cox.pluginapi.Widget
import cox.pluginapi.withinLimits
import cox.render.Link
import cox.render.Modifier
import cox.render.Theme
import cox.render.ThemeToken
import cox.sanitize.sanitizeWith
import tessera.core.BorderStyle
import tessera.core.Buffer
import tessera.core.Canvas
import tessera.core.Line
import tessera.core.Rect
import tessera.core.Span
import cox.pluginapi.Span as PluginSpan
import cox.render.Line as CoxLine
import cox.render.Span as CoxSpan
import cox.render.Style as CoxStyle

/**
 * Draws a plugin's widget tree (the archive's `plugin_ui.rs`, PL§8). Here a style token becomes a theme colour and
 * every plugin string passes the same sanitizer as a transcript cell's text. A tree over the PL§8 caps draws one
 * placeholder line. A span's link is a [Link.To], which the frame confines to `https://` and workspace paths before
 * it becomes OSC 8.
 */
internal class PluginWidgets(
    private val theme: Theme,
    private val paint: Paint,
    /** `-v`'s visible removal glyphs. */
    private val marks: Boolean,
) {
    /** Draws [widget] into [area] of [buffer]. */
    fun render(
        widget: Widget,
        buffer: Buffer,
        area: Rect,
    ) {
        if (widget.withinLimits()) {
            draw(widget, buffer, area)
        } else {
            paint.draw(buffer, area, listOf(CoxLine(listOf(CoxSpan(TOO_LARGE, token(StyleToken.Dim))))))
        }
    }

    /**
     * [widget] as a transcript cell's rows, [width] wide and as tall as the tree asks ([rows]): what stands in for a
     * finished cell's own look.
     */
    fun cell(
        widget: Widget,
        width: Int,
    ): Buffer {
        val height = if (widget.withinLimits()) rows(widget).coerceIn(1, MAX_ROWS) else 1
        return Buffer(width.coerceAtLeast(1), height).also { render(widget, it, Rect(0, 0, it.width, height)) }
    }

    /** [widget] drawn [width] by [height] and read back as one line per row, trailing blanks dropped. */
    fun lines(
        widget: Widget,
        width: Int,
        height: Int,
    ): List<Line> {
        val buffer = Buffer(width.coerceAtLeast(1), height.coerceAtLeast(1))
        render(widget, buffer, Rect(0, 0, buffer.width, buffer.height))
        return (0 until buffer.height).map { rowLine(buffer, it) }
    }

    private fun draw(
        widget: Widget,
        buffer: Buffer,
        area: Rect,
    ) {
        if (area.width <= 0 || area.height <= 0) return
        when (widget) {
            is Widget.Text -> {
                paint.draw(buffer, area, widget.lines.map { CoxLine(it.map(::span)) })
            }

            // The terminal cannot show the picture, so its label stands in for it as one dim line (PL§15.6).
            is Widget.Image -> {
                paint.draw(
                    buffer,
                    area,
                    listOf(CoxLine(listOf(span(PluginSpan(widget.alt, StyleToken.Dim))))),
                )
            }

            is Widget.SelectList -> {
                list(widget, buffer, area)
            }

            is Widget.Table -> {
                table(widget, buffer, area)
            }

            is Widget.KeyValue -> {
                keyValue(widget, buffer, area)
            }

            is Widget.Gauge -> {
                gauge(widget, buffer, area)
            }

            is Widget.Stack -> {
                stack(widget, buffer, area)
            }

            is Widget.Block -> {
                block(widget, buffer, area)
            }
        }
    }

    // The selected row gets the marker and the selection style over the whole row; the others keep their own
    // styles behind a blank of the marker's width.
    private fun list(
        widget: Widget.SelectList,
        buffer: Buffer,
        area: Rect,
    ) {
        val selected = widget.selected?.toInt()
        val indent = if (selected == null) "" else " ".repeat(MARKER.length)
        val rows =
            widget.items.mapIndexed { i, item ->
                val prefix = if (i == selected) MARKER else indent
                CoxLine(listOf(CoxSpan(prefix)) + item.map(::span))
            }
        paint.draw(buffer, area, rows)
        val row = selected?.takeIf { it < area.height } ?: return
        val over = paint.style(token(StyleToken.Selection).with(Modifier.BOLD))
        for (x in 0 until area.width) buffer.patchStyle(area.x + x, area.y + row, over)
    }

    // A column without a width shares what the fixed ones leave; one blank column between cells, as ratatui spaces
    // them; the header row is bold from edge to edge.
    private fun table(
        widget: Widget.Table,
        buffer: Buffer,
        area: Rect,
    ) {
        val columns = (widget.rows.map { it.size } + widget.header.size).max()
        if (columns == 0) return
        val gaps = columns - 1
        val widths = split(area.width - gaps, List(columns) { widget.widths.getOrNull(it)?.toInt() })
        val rows = listOf(widget.header) + widget.rows
        for ((y, cells) in rows.withIndex()) {
            if (y >= area.height) break
            var x = 0
            for ((column, width) in widths.withIndex()) {
                cells.getOrNull(column)?.let {
                    paint.draw(buffer, Rect(area.x + x, area.y + y, width, 1), listOf(CoxLine(listOf(span(it)))))
                }
                x += width + 1
            }
        }
        val bold = paint.style(CoxStyle.BOLD)
        for (x in 0 until area.width) buffer.patchStyle(area.x + x, area.y, bold)
    }

    // Keys in bold, padded to the widest, then a colon and the values.
    private fun keyValue(
        widget: Widget.KeyValue,
        buffer: Buffer,
        area: Rect,
    ) {
        val keys = widget.rows.map { span(it.key) }
        val pad = keys.maxOfOrNull { TERMINAL_COLUMNS.of(it.text) } ?: 0
        val lines =
            keys.zip(widget.rows) { key, row ->
                val gap = " ".repeat(pad - TERMINAL_COLUMNS.of(key.text) + 1)
                val bold = key.copy(style = key.style.with(Modifier.BOLD))
                CoxLine(listOf(bold, CoxSpan(":$gap")) + row.values.map(::span))
            }
        paint.draw(buffer, area, lines)
    }

    // The label, a blank, then a line filled to the ratio: a distinct filled glyph, so the ratio reads under
    // `NO_COLOR` too. A ratio out of range or not a number is clamped, never drawn past the line.
    private fun gauge(
        widget: Widget.Gauge,
        buffer: Buffer,
        area: Rect,
    ) {
        val ratio = if (widget.ratio.isFinite()) widget.ratio.coerceIn(0.0, 1.0) else 0.0
        val label = span(widget.label)
        paint.draw(buffer, Rect(area.x, area.y, area.width, 1), listOf(CoxLine(listOf(label))))
        val start = TERMINAL_COLUMNS.of(label.text) + 1
        val length = (area.width - start).coerceAtLeast(0)
        val filled = (length * ratio).toInt()
        val canvas = Canvas(buffer, area)
        canvas.hline(start, 0, filled, FILLED, paint.style(token(StyleToken.Accent)))
        canvas.hline(start + filled, 0, length - filled, UNFILLED, paint.style(token(StyleToken.Dim)))
    }

    private fun stack(
        widget: Widget.Stack,
        buffer: Buffer,
        area: Rect,
    ) {
        val sizes = List(widget.children.size) { widget.sizes.getOrNull(it)?.toInt() }
        val total = if (widget.vertical) area.height else area.width
        var at = 0
        for ((child, size) in widget.children.zip(split(total, sizes))) {
            val part =
                if (widget.vertical) {
                    Rect(area.x, area.y + at, area.width, size)
                } else {
                    Rect(area.x + at, area.y, size, area.height)
                }
            draw(child, buffer, part)
            at += size
        }
    }

    private fun block(
        widget: Widget.Block,
        buffer: Buffer,
        area: Rect,
    ) {
        Canvas(buffer, area).border(border = BorderStyle.Single, style = paint.style(token(StyleToken.Border)))
        val inner = area.inset(1)
        widget.title?.let {
            paint.draw(buffer, Rect(inner.x, area.y, inner.width, 1), listOf(CoxLine(listOf(span(it)))))
        }
        draw(widget.child, buffer, inner)
    }

    // Inside one span a newline or a tab would break the cell grid, so both become a space.
    private fun span(s: PluginSpan): CoxSpan {
        var style = token(s.style)
        if (s.bold) style = style.with(Modifier.BOLD)
        if (s.italic) style = style.with(Modifier.ITALIC)
        val clean = sanitizeWith(s.text, marks).replace('\n', ' ').replace('\t', ' ')
        return CoxSpan(clean, style, s.link?.let(Link::To))
    }

    private fun token(token: StyleToken): CoxStyle = CoxStyle(fg = theme[ThemeToken.valueOf(TOKENS.getValue(token))])

    companion object {
        /** What an over-cap tree draws instead of itself. */
        const val TOO_LARGE: String = "plugin output too large"

        private const val MARKER = "> "
        private const val FILLED = "━"
        private const val UNFILLED = "─"

        /** The most rows a plugin's cell may take, so one tree cannot flood the transcript. */
        private const val MAX_ROWS = 256

        /** The rows [widget] fills as a cell: a slot has a fixed height, a cell takes the tree's own. */
        fun rows(widget: Widget): Int =
            when (widget) {
                is Widget.Text -> widget.lines.size
                is Widget.SelectList -> widget.items.size
                is Widget.Table -> widget.rows.size + 1
                is Widget.KeyValue -> widget.rows.size
                is Widget.Gauge, is Widget.Image -> 1
                is Widget.Stack -> stackRows(widget)
                is Widget.Block -> rows(widget.child) + 2
            }

        private fun stackRows(stack: Widget.Stack): Int =
            if (stack.vertical) {
                stack.children.withIndex().sumOf { (i, child) -> stack.sizes.getOrNull(i)?.toInt() ?: rows(child) }
            } else {
                stack.children.maxOfOrNull(::rows) ?: 0
            }

        /** Row [y] of [buffer] as runs of one style, trailing blanks dropped; a wide glyph's second cell is skipped. */
        fun rowLine(
            buffer: Buffer,
            y: Int,
        ): Line {
            val spans = mutableListOf<Span>()
            for (x in 0 until buffer.width) {
                val symbol = buffer.symbol(x, y)
                if (symbol == Buffer.CONTINUATION) continue
                val style = buffer.style(x, y)
                val last = spans.lastOrNull()
                if (last != null && last.style == style) {
                    spans[spans.lastIndex] = Span(last.text + symbol, style)
                } else {
                    spans += Span(symbol, style)
                }
            }
            while (spans.isNotEmpty()) {
                val last = spans.last()
                val kept = last.text.trimEnd()
                if (kept.isNotEmpty()) {
                    spans[spans.lastIndex] = Span(kept, last.style)
                    break
                }
                spans.removeAt(spans.lastIndex)
            }
            return Line(spans)
        }

        // The plugin contract's tokens are the theme's own, under the theme's names.
        private val TOKENS: Map<StyleToken, String> =
            StyleToken.entries.associateWith { token ->
                token.name.replace(Regex("([a-z])([A-Z])"), "$1_$2").uppercase()
            }

        /**
         * [total] cells shared out as a ratatui layout of `Length` and `Fill(1)` constraints does: each fixed size
         * first, cut to what is left, then the rest in equal parts to the parts without one, the earlier ones taking
         * the remainder.
         */
        fun split(
            total: Int,
            sizes: List<Int?>,
        ): List<Int> {
            var left = total.coerceAtLeast(0)
            val fixed =
                sizes.map { size ->
                    size?.let { minOf(it, left).also { used -> left -= used } }
                }
            val fills = fixed.count { it == null }
            if (fills == 0) return fixed.map { it ?: 0 }
            val share = left / fills
            var extra = left % fills
            return fixed.map { size ->
                size ?: (share + if (extra > 0) 1.also { extra-- } else 0)
            }
        }
    }
}
