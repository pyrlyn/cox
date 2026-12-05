package cox.tui

import cox.pluginapi.Slot
import cox.pluginapi.Widget
import cox.pluginapi.withinLimits
import tessera.core.Buffer
import tessera.core.Line
import tessera.core.Rect

/** The most rows a plugin's cell may take, so one tree cannot flood the transcript. */
private const val MAX_ROWS = 256

/**
 * [widget] as a transcript cell's rows, [width] wide and as tall as the tree asks ([PluginWidgets.rows]): what stands
 * in for a finished cell's own look.
 */
internal fun PluginWidgets.cell(
    widget: Widget,
    width: Int,
): Buffer {
    val height = if (widget.withinLimits()) PluginWidgets.rows(widget).coerceIn(1, MAX_ROWS) else 1
    return Buffer(width.coerceAtLeast(1), height).also { render(widget, it, Rect(0, 0, it.width, height)) }
}

/** [widget] drawn [width] by [height] and read back as one line per row, trailing blanks dropped. */
internal fun PluginWidgets.lines(
    widget: Widget,
    width: Int,
    height: Int,
): List<Line> {
    val buffer = Buffer(width.coerceAtLeast(1), height.coerceAtLeast(1))
    render(widget, buffer, Rect(0, 0, buffer.width, buffer.height))
    return (0 until buffer.height).map { PluginWidgets.rowLine(buffer, it) }
}

/** [buffer]'s rows as lines, which a card takes as its body. */
internal fun bufferLines(buffer: Buffer): List<Line> = (0 until buffer.height).map { PluginWidgets.rowLine(buffer, it) }

/** A plugin's overlay: its last render over the whole region, or a placeholder until one lands. */
internal fun pluginOverlay(
    state: State,
    id: String,
    frame: Buffer,
    area: Rect,
    paint: Paint,
) {
    val widget = pluginWidget(state, id, Slot.Overlay)
    if (widget != null) {
        PluginWidgets(state.theme, paint, state.marks).render(widget, frame, area)
    } else {
        paint.draw(frame, area, listOf(pluginOverlayPlaceholder(id, state.theme)))
    }
    state.hoverRows = HoverRows()
}
