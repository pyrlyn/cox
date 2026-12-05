package cox.tui

import cox.pluginapi.Slot
import cox.protocol.TodoState
import cox.render.Link
import cox.render.Look
import cox.sanitize.sanitize
import tessera.core.Buffer
import tessera.core.Line
import tessera.core.Size
import tessera.ui.Modifier
import tessera.ui.Theme
import tessera.ui.Ui
import tessera.ui.UiRuntime
import tessera.widgets.CardPhase
import tessera.widgets.CheckState
import tessera.widgets.ChecklistItem
import tessera.widgets.StatusSegment
import tessera.widgets.banner
import tessera.widgets.checklist
import tessera.widgets.railCard
import tessera.widgets.statusLine
import cox.render.Line as CoxLine
import cox.render.Style as CoxStyle

/** Rows a card can never need: the header, the fold's hint and the last row. */
private const val CARD_FIXED_ROWS = 3

/** The rail and the space after it, which a body row loses to the card's left edge. */
private const val RAIL_COLUMNS = 2

/**
 * [content] drawn [width] columns wide into at most [rows] rows, cut to the rows it used: a widget measures itself,
 * a scrollback buffer does not. The clock stands still, so a spinner shows the frame its tick asks for.
 */
internal fun uiRows(
    theme: Theme,
    width: Int,
    rows: Int,
    content: Ui.() -> Unit,
): Buffer {
    val runtime = UiRuntime(theme, { 0L }, content)
    runtime.update(Size(width, rows))
    val drawn = runtime.render()
    val used = (drawn.height - 1 downTo 0).firstOrNull { y -> drawn.row(y).isNotBlank() }?.plus(1) ?: 0
    return Buffer(width, used).also { out -> copyRows(drawn, 0, out, 0, used) }
}

/** Copies [count] rows of [from], starting at [fromY], into [to] at [toY]; wide characters keep their halves. */
internal fun copyRows(
    from: Buffer,
    fromY: Int,
    to: Buffer,
    toY: Int,
    count: Int,
) {
    for (dy in 0 until count) {
        for (x in 0 until minOf(from.width, to.width)) {
            val symbol = from.symbol(x, fromY + dy)
            if (symbol != Buffer.CONTINUATION) to.setCell(x, toY + dy, symbol, from.style(x, fromY + dy))
        }
    }
}

/**
 * A tool card through tessera's [railCard]: the parts come worked out from the cell ([cardParts]). A plugin's
 * rendering of the call ([plugin], drawn at the card's inner width) replaces the output only: the header, the diff
 * and the footer stay the card's own, so a renderer cannot hide what ran or what changed. It never folds.
 */
internal fun cardRows(
    parts: CardParts,
    look: Look,
    paint: Paint,
    plugin: ((inner: Int) -> List<Line>)? = null,
): Buffer {
    val width = look.width.coerceAtLeast(1)
    val inner = (width - RAIL_COLUMNS).coerceAtLeast(1)
    val body = plugin?.invoke(inner) ?: parts.body.map(paint::line)
    val bound = CARD_FIXED_ROWS + parts.diff.size + body.sumOf { it.width / inner + 1 }
    val pending = parts.stage == CardStage.Pending
    val header = parts.header
    val diff: (Ui.() -> Unit)? =
        if (parts.diff.isEmpty()) {
            null
        } else {
            { text(parts.diff.map(paint::line), wrap = false) }
        }
    val rows =
        uiRows(paint.theme(look.colors, look.glyphs), width, bound) {
            railCard(
                title = header.title,
                phase = phase(parts.stage),
                body = body,
                subject = header.subject.ifEmpty { null },
                meta = header.meta,
                icon = header.icon,
                footer = if (pending) null else paint.line(parts.last),
                status = if (pending) parts.last.text else null,
                expanded = plugin != null || parts.folding.expanded,
                foldHint = { paint.line(parts.folding.hint(it)) },
                rail = if (pending) null else look.glyphs.quote,
                separator = " ${look.glyphs.sep} ",
                tick = look.tick,
                reducedMotion = look.still,
                content = diff,
            )
        }
    // A file tool's subject links where the header shows it whole, after the title so a path named like the tool is
    // not taken for it.
    if (header.linksSubject) paint.links.markText(rows, 0, header.title, header.subject, Link.Shown)
    return rows
}

private fun phase(stage: CardStage): CardPhase =
    when (stage) {
        CardStage.Pending -> CardPhase.Pending
        CardStage.Done -> CardPhase.Done
        CardStage.Failed -> CardPhase.Failed
    }

/**
 * The status row's segments as the widget takes them: the plugins' `status.left` segments, the built-in ones, then
 * the plugins' `status.right`. The pinned ones never drop; a plugin's drops before any built-in.
 */
internal fun statusSegments(
    state: State,
    paint: Paint,
): List<StatusSegment> {
    val plugins = { side: Slot ->
        state.pluginSlots.filter { it.slot == side }.mapNotNull { pluginSegment(state, it, paint) }
    }
    val builtIn =
        StatusLine.parts(state).map { part ->
            StatusSegment(paint.line(part.content), if (part.keep) StatusSegment.PINNED else 0)
        }
    return plugins(Slot.StatusLeft) + builtIn + plugins(Slot.StatusRight)
}

/** Below every built-in segment, so a narrow row loses the plugins' first. */
private const val PLUGIN_PRIORITY = -1

/**
 * A plugin's segment: its last good render drawn [SEGMENT_COLS] wide through the widget renderer (the one sanitizing
 * boundary) and read back, or `⚠ <id> slow` once the slot stopped. Nothing while it has not rendered.
 */
private fun pluginSegment(
    state: State,
    slot: PluginSlot,
    paint: Paint,
): StatusSegment? {
    val line =
        if (slot.stopped) {
            paint.line(CoxLine.styled("⚠ ${sanitize(slot.plugin)} slow", CoxStyle(fg = state.theme.warn)))
        } else {
            val widget = slot.widget ?: return null
            PluginWidgets(state.theme, paint, state.marks).lines(widget, SEGMENT_COLS, 1).single()
        }
    return StatusSegment(line, PLUGIN_PRIORITY).takeIf { line.plainText.isNotEmpty() }
}

/**
 * The status row through tessera's [statusLine], fitted to [width] by display cells, where the archive counted bytes
 * and dropped segments earlier (k6-tui.md); droppable segments go from the right. Pinned segments that still
 * overflow are cut where a terminal would cut them, without an ellipsis, as the archive's row was.
 */
internal fun statusRow(
    state: State,
    width: Int,
    paint: Paint,
): Buffer {
    val base = paint.style(cox.render.Style.DIM)
    val theme = paint.theme(state.theme, state.glyphs)
    val row =
        uiRows(theme.copy(glyphs = theme.glyphs.copy(ellipsis = "")), width, 1) {
            statusLine(statusSegments(state, paint), separator = StatusLine.separator(state), style = base)
        }
    // The archive laid the row's dim style under the whole width, past the last segment too.
    for (x in 0 until if (row.height > 0) row.width else 0) {
        val symbol = row.symbol(x, 0)
        if (symbol != Buffer.CONTINUATION) row.setCell(x, 0, symbol, base + row.style(x, 0))
    }
    return row
}

/** The security banner: a filled `!` badge and the message, bold, in the error colour. */
internal fun bannerRow(
    state: State,
    alert: Banner,
    width: Int,
    paint: Paint,
): Buffer = uiRows(paint.theme(state.theme, state.glyphs), width, 1) { banner(alert.text) }

/** The todo panel: a title row and one row per item, indented one column like the rest of the screen. */
internal fun todoRows(
    state: State,
    width: Int,
    paint: Paint,
): Buffer {
    val items =
        state.todo.map {
            val check =
                when (it.state) {
                    TodoState.DONE -> CheckState.Done
                    TodoState.IN_PROGRESS -> CheckState.Active
                    TodoState.PENDING -> CheckState.Pending
                }
            ChecklistItem(it.text, check)
        }
    return uiRows(paint.theme(state.theme, state.glyphs), width, state.todo.size * width + 1) {
        checklist(items, Modifier.padding(0, 0, 0, 1), title = "todo")
    }
}
