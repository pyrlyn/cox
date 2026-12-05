package cox.tui

import cox.render.Line
import cox.render.Style
import cox.sanitize.sanitize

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
        is Modal.PluginGrant -> grantLines(open.dialog, state.glyphs, state.theme)
        is Modal.PluginRemove -> removeLines(open, state.theme)
        else -> emptyList()
    }

private fun pickerLines(
    state: State,
    picker: Picker,
): List<Line> = picker.lines(state.glyphs, state.theme)
