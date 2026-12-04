package cox.tui

import cox.render.Line
import cox.render.Style
import cox.sanitize.sanitize

/** Picker rows shown at once; the picker slice brings the archive's scrolling list. */
private const val PICKER_ROWS = 8

/**
 * The band an open modal draws above the composer, [width] columns wide: what is asked and the keys that answer.
 * Overlays draw over the transcript instead, so they have no band. The picker slice replaces the picker's rows with
 * the archive's.
 */
public fun modalLines(
    state: State,
    width: Int = state.term.first,
): List<Line> =
    when (val open = state.modal) {
        is Modal.Approval -> approvalLines(state, open, width)
        is Modal.Question -> questionLines(state, open)
        is Modal.Choose -> pickerLines(state, open.picker)
        is Modal.EditTheme -> open.editor.lines(state.glyphs, state.theme)
        else -> emptyList()
    }

private fun pickerLines(
    state: State,
    picker: Picker,
): List<Line> {
    val g = state.glyphs
    val rows =
        picker.matches.take(PICKER_ROWS).mapIndexed { i, row ->
            if (i == picker.selected) {
                Line.styled(" ${g.cursor} ${sanitize(row)}", Style(fg = state.theme.selection))
            } else {
                Line.raw("   ${sanitize(row)}")
            }
        }
    val title = " ${picker.kind.prefix}${sanitize(picker.query)}"
    return listOf(Line.styled(title, Style.BOLD)) + rows
}
