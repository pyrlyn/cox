package cox.tui

import cox.render.Interaction
import cox.render.Pointer

/**
 * What the last frame put where the mouse can reach it, in rows of the live region: the tool [cards] a click folds,
 * each with its transcript index, and the [text] rows of the transcript band. The view records it on every draw, so
 * a click or a move is tested against what is on screen, not against what the state would draw now.
 */
public class HoverRows(
    public val cards: List<Pair<IntRange, Int>> = emptyList(),
    public val text: IntRange = IntRange.EMPTY,
)

/**
 * A mouse move: the pointer shape for what is under [row], decided by [Pointer.of] from the two facts a click acts
 * on. A card row is clickable only with no modal open, since a click behind one does nothing. Silent without OSC 22,
 * so a terminal that cannot draw the shape is never sent it, and silent when the shape is the one already set.
 */
internal fun hover(
    state: State,
    row: Int,
): List<Cmd> {
    val rows = state.hoverRows
    val clickable = state.modal == null && rows.cards.any { row in it.first }
    val want = Pointer.of(Interaction(clickable = clickable, selectable = row in rows.text))
    if (!state.caps.osc22 || want == state.pointer) return emptyList()
    state.pointer = want
    return listOf(Cmd.Pointer(want))
}

/** A left click on a tool card folds or opens it, as `Ctrl+E` does the last one; anywhere else it does nothing. */
internal fun click(
    state: State,
    row: Int,
): List<Cmd> {
    if (state.modal != null) return emptyList()
    state.hoverRows.cards
        .firstOrNull { row in it.first }
        ?.let { toggleFold(state, it.second) }
    return emptyList()
}

/** Transcript index [i] forced open past its fold, or folded again. */
internal fun toggleFold(
    state: State,
    i: Int,
) {
    if (!state.expanded.remove(i)) state.expanded += i
}
