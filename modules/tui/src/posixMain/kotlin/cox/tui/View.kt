package cox.tui

import cox.pluginapi.Slot
import cox.render.Look
import cox.render.diffViewLines
import tessera.core.Buffer
import tessera.core.Canvas
import tessera.core.Position
import tessera.core.Rect
import cox.render.Line as CoxLine

/** The composer grows with its text up to this many rows, then scrolls. */
private const val COMPOSER_ROWS = 5

/** The prompt glyph's column and the space after it. */
private const val PROMPT_COLUMNS = 2

/** The live region, drawn from the state alone, so the loop and the scene tests draw through the same function. */
public object View {
    /** The region [width] by [height], as a fresh buffer. */
    public fun render(
        state: State,
        width: Int,
        height: Int,
    ): Buffer = Buffer(width, height).also { draw(state, it) }

    /**
     * One cell's rows at [look]'s width: the scrollback and the transcript draw cells the same way. A plugin's
     * rendering stands in for a reply's text, and for a tool card's output only.
     */
    internal fun cell(
        cell: Cell,
        look: Look,
        paint: Paint,
    ): Buffer {
        val render = (cell as? Cell.Tool)?.render ?: (cell as? Cell.Assistant)?.render
        val widget = (render as? ItemRender.Plugin)?.widget
        val plugin = PluginWidgets(look.colors, paint, look.marks)
        if (widget != null && cell is Cell.Assistant) return plugin.cell(widget, look.width)
        return when (val drawn = drawCell(cell, look)) {
            is CellDraw.Lines -> {
                paint.rows(drawn.lines, look.width)
            }

            is CellDraw.Card -> {
                val body = widget?.let { tree -> { inner: Int -> bufferLines(plugin.cell(tree, inner)) } }
                cardRows(drawn.parts, look, paint, body)
            }
        }
    }

    private fun bufferLines(buffer: Buffer): List<tessera.core.Line> =
        (0 until buffer.height).map { PluginWidgets.rowLine(buffer, it) }

    /**
     * Draws [state] into [frame], bottom up: the status row, the status command's row, the composer, the queue and
     * the modal band above it, the todo panel, the banner on top, and the transcript (or an overlay) in what is
     * left. Returns where the cursor goes; [paint] keeps the link marks of what it drew.
     */
    public fun draw(
        state: State,
        frame: Buffer,
    ): Position = draw(state, frame, Paint(state.depth))

    internal fun draw(
        state: State,
        frame: Buffer,
        paint: Paint,
    ): Position {
        val width = frame.width
        val bands = Bands(width, frame.height)
        val status = statusRow(state, width, paint)
        blit(status, frame, bands.take(1))
        scriptLine(state, width)?.let { line -> paint.draw(frame, bands.take(1), listOf(line)) }
        val input = bands.take(state.composer.lineCount.coerceIn(1, COMPOSER_ROWS))
        val queue = queueLines(state)
        paint.draw(frame, bands.take(queue.size), queue)
        val band = modalLines(state, width)
        paint.draw(frame, bands.take(band.size), band)
        // An open plugin panel keeps its rows even before its first render, and leaves the transcript one row.
        state.pluginPanel?.let { id ->
            val area = bands.take(minOf(PANEL_ROWS, bands.bottom - 1))
            pluginWidget(state, id, Slot.Panel)?.let { PluginWidgets(state.theme, paint, state.marks).render(it, frame, area) }
        }
        if (state.showTodo) {
            val todo = todoRows(state, width, paint)
            blit(todo, frame, bands.take(todo.height))
        }
        val banner = state.banner?.takeIf { bands.bottom > 0 }?.let { bannerRow(state, it, width, paint) }
        val top = if (banner != null) 1 else 0
        banner?.let { blit(it, frame, Rect(0, 0, width, 1)) }
        transcript(state, frame, Rect(0, top, width, (bands.bottom - top).coerceAtLeast(0)), paint)
        return composer(state, frame, input, paint)
    }

    /** The rows still free above the bands taken so far, handed out from the bottom of the region. */
    private class Bands(
        val width: Int,
        var bottom: Int,
    ) {
        fun take(rows: Int): Rect {
            val n = rows.coerceIn(0, bottom)
            bottom -= n
            return Rect(0, bottom, width, n)
        }
    }

    /** The transcript scrolled from its end, or the overlay in front of it scrolled from its start. */
    private fun transcript(
        state: State,
        frame: Buffer,
        area: Rect,
        paint: Paint,
    ) {
        val look = state.look(area.width)
        // A plugin's overlay is its last render over the whole region, or a placeholder until one lands.
        (state.modal as? Modal.Plugin)?.let { open ->
            val widget = pluginWidget(state, open.id, Slot.Overlay)
            if (widget != null) {
                PluginWidgets(state.theme, paint, state.marks).render(widget, frame, area)
            } else {
                paint.draw(frame, area, listOf(pluginOverlayPlaceholder(open.id, state.theme)))
            }
            state.hoverRows = HoverRows()
            return
        }
        val overlay: List<CoxLine>? =
            when (val open = state.modal) {
                is Modal.Diff -> diffViewLines(open.text, look)
                Modal.Help -> helpLines(state, area.width)
                Modal.Context -> contextLines(state.status, state.glyphs, state.theme, area.width)
                is Modal.Agents -> agentsLines(state, open)
                else -> null
            }
        if (overlay != null) {
            val scroll = (state.modal as? Modal.Diff)?.scroll ?: 0
            val from = scroll.coerceAtMost((overlay.size - area.height).coerceAtLeast(0))
            paint.draw(frame, area, overlay, from)
            state.hoverRows = HoverRows(text = area.y until area.y + (overlay.size - from).coerceIn(0, area.height))
            return
        }
        // A sibling session's rollout reads from its top through the same cell renderer; its scroll is clamped here,
        // since only the view knows how many rows the cells wrap to.
        val rollout = state.modal as? Modal.Transcript
        val cells = rollout?.cells?.map { cell(it, look, paint) } ?: cellRows(state, look, paint)
        val total = cells.sumOf { it.height }
        val fromEnd = (total - (area.height + state.scroll)).coerceAtLeast(0)
        var skip = rollout?.scroll?.coerceAtMost((total - area.height).coerceAtLeast(0)) ?: fromEnd
        var y = area.y
        val cards = mutableListOf<Pair<IntRange, Int>>()
        cells.forEachIndexed { i, rows ->
            val from = skip.coerceAtMost(rows.height)
            skip -= from
            val count = (rows.height - from).coerceAtMost(area.y + area.height - y)
            if (count > 0) {
                copyRows(rows, from, frame, y, count)
                paint.links.copy(rows, from, frame, y, count)
            }
            // Only the session's own cards fold on a click; a rollout's cells are not in the transcript.
            if (count > 0 && rollout == null && state.transcript[i] is Cell.Tool) cards += (y until y + count) to i
            y += count.coerceAtLeast(0)
        }
        state.hoverRows = HoverRows(cards, area.y until y)
    }

    /**
     * Every cell still held, as rows. `Ctrl+E` reaches only the last tool card, which keeps its `Ctrl+E` hint while
     * folded; any other card the user opened stays open.
     */
    private fun cellRows(
        state: State,
        look: Look,
        paint: Paint,
    ): List<Buffer> {
        val lastTool = state.transcript.indexOfLast { it is Cell.Tool }
        return state.transcript.mapIndexed { i, c ->
            val open =
                when {
                    i == lastTool -> i in state.expanded
                    i in state.expanded -> true
                    else -> null
                }
            cell(c, look.copy(expandLast = open), paint)
        }
    }

    /** The prompt in the mode's colour, then the text, or the context's key hints while it is empty. */
    private fun composer(
        state: State,
        frame: Buffer,
        area: Rect,
        paint: Paint,
    ): Position {
        val mode = CoxLine.styled(state.glyphs.mode(state.mode), cox.render.Style(fg = state.theme.mode(state.mode)))
        paint.draw(frame, Rect(area.x, area.y, PROMPT_COLUMNS, area.height), listOf(mode))
        val text = Rect(area.x + PROMPT_COLUMNS, area.y, (area.width - PROMPT_COLUMNS).coerceAtLeast(0), area.height)
        if (state.composer.text.isEmpty()) {
            val hint = hintLine(state, text.width)
            // The archive drew the hints as a line widget, which lays its style under the whole row, not just the text.
            val under = paint.style(hint.style)
            for (y in text.y until text.y + text.height) {
                for (x in text.x until text.x + text.width) frame.patchStyle(x, y, under)
            }
            paint.draw(frame, text, listOf(hint))
        }
        return composerText(state, frame, text)
    }

    /**
     * The composer's lines, scrolled so the cursor's row shows, the cursor cell in reverse video as the archive's text
     * area drew it. The cursor's column counts display columns, so it lands right after wide text.
     */
    private fun composerText(
        state: State,
        frame: Buffer,
        text: Rect,
    ): Position {
        val lines = state.composer.textArea.lines
        val cursor = state.composer.cursor
        val first = (cursor.row - text.height + 1).coerceAtLeast(0)
        val typed = state.composer.text.isNotEmpty()
        val canvas = Canvas(frame, text)
        if (typed) for (y in 0 until text.height) lines.getOrNull(first + y)?.let { canvas.text(0, y, it) }
        val line = lines.getOrNull(cursor.row).orEmpty()
        val col = state.columns.of(TextLines.codePoints(line).take(cursor.col).joinToString(""))
        val x = (text.x + col).coerceAtMost(text.x + text.width - 1).coerceAtLeast(text.x)
        val y = (text.y + cursor.row - first).coerceAtMost(text.y + text.height - 1).coerceAtLeast(text.y)
        if (typed && frame.inBounds(x, y)) frame.patchStyle(x, y, tessera.core.Style(reverse = true))
        return Position(x, y)
    }

    private fun blit(
        rows: Buffer,
        frame: Buffer,
        area: Rect,
    ) = copyRows(rows, 0, frame, area.y, area.height.coerceAtMost(rows.height))
}
