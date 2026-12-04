package cox.tui

import cox.render.Line
import cox.render.Style
import cox.sanitize.sanitize

/** Picker rows shown at once; the picker slice brings the archive's scrolling list. */
private const val PICKER_ROWS = 8

/**
 * The band an open modal draws above the composer, enough to answer it: what is asked and the keys that answer.
 * Overlays draw over the transcript instead, so they have no band. The modal and picker slices replace these rows
 * with the archive's.
 */
public fun modalLines(state: State): List<Line> =
    when (val open = state.modal) {
        is Modal.Approval -> approvalLines(state, open)
        is Modal.Question -> questionLines(state, open)
        is Modal.Choose -> pickerLines(state, open.picker)
        is Modal.EditTheme -> open.editor.lines(state.glyphs, state.theme)
        else -> emptyList()
    }

private fun asker(agent: String?): String = agent?.let { "${sanitize(it)} asks: " }.orEmpty()

private fun approvalLines(
    state: State,
    open: Modal.Approval,
): List<Line> {
    val call = open.call
    val ask = "${asker(open.agent)}${state.glyphs.tool} ${sanitize(call.name)} ${sanitize(call.subject)}"
    return listOf(
        Line.styled(" $ask", Style.BOLD.fg(state.theme.warn)),
        Line.styled(" [y]es  [s]ession  [n]o", Style(fg = state.theme.dim)),
    )
}

private fun questionLines(
    state: State,
    open: Modal.Question,
): List<Line> {
    val head = Line.styled(" ${asker(open.agent)}${sanitize(open.question)}", Style.BOLD.fg(state.theme.accent))
    val options = open.options.mapIndexed { i, option -> Line.raw("   ${i + 1}) ${sanitize(option)}") }
    return listOf(head) + options + Line.styled(" Esc dismisses", Style(fg = state.theme.dim))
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
