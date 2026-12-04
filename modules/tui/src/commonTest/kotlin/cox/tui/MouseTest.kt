package cox.tui

import cox.render.Pointer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val CARD_TOP = 2
private const val TEXT_ROW = 5
private const val TEXT_END = 8
private const val EMPTY_ROW = 12

/** The archive's T5.9 pointer and T22.9 click tests: the rule is `:render`'s, the rows are the last frame's. */
class MouseTest {
    /** Rows 2 and 3 are a tool card (a click folds it), rows 2 to 7 transcript text, anything else empty. */
    private fun pointed(osc22: Boolean = true): State =
        fresh().apply {
            caps = Caps(osc22 = osc22)
            hoverRows = HoverRows(listOf(CARD_TOP..CARD_TOP + 1 to 0), CARD_TOP until TEXT_END)
        }

    private fun moved(
        state: State,
        row: Int,
    ): List<Cmd> = update(state, Msg.Hover(row))

    @Test
    fun aMoveAsksForThePointerTheSharedRulePicks() {
        val state = pointed()
        // A foldable card row is clickable, which outranks selectable.
        assertEquals(listOf(Cmd.Pointer(Pointer.Action)), moved(state, CARD_TOP))
        assertEquals(listOf(Cmd.Pointer(Pointer.Text)), moved(state, TEXT_ROW))
        assertEquals(listOf(Cmd.Pointer(Pointer.Default)), moved(state, EMPTY_ROW))
    }

    @Test
    fun aMoveInsideTheSameShapeAsksForNothing() {
        val state = pointed()
        moved(state, TEXT_ROW)
        assertEquals(emptyList(), moved(state, TEXT_ROW + 1))
        assertEquals(emptyList(), moved(state, TEXT_ROW))
        // The arrow is the starting shape, so empty space first asks for none.
        assertEquals(emptyList(), moved(pointed(), EMPTY_ROW))
    }

    @Test
    fun aTerminalWithoutOsc22IsNeverAskedForAShape() {
        val state = pointed(osc22 = false)
        assertEquals(emptyList(), moved(state, CARD_TOP))
        assertEquals(Pointer.Default, state.pointer)
    }

    @Test
    fun anOpenModalMakesACardRowPlainText() {
        val state = pointed().apply { modal = Modal.Help }
        // A click does nothing behind a modal, so the row is not clickable.
        assertEquals(listOf(Cmd.Pointer(Pointer.Text)), moved(state, CARD_TOP))
    }

    @Test
    fun aClickOnACardFoldsItOpenAndBack() {
        val state = pointed()
        update(state, Msg.Click(CARD_TOP + 1))
        assertEquals(setOf(0), state.expanded, "a click on the folded card should force it open")
        update(state, Msg.Click(CARD_TOP))
        assertTrue(state.expanded.isEmpty(), "a second click should fold the card back")
    }

    @Test
    fun aClickOffACardOrBehindAModalDoesNothing() {
        val state = pointed()
        update(state, Msg.Click(TEXT_ROW))
        assertTrue(state.expanded.isEmpty())
        state.modal = Modal.Help
        update(state, Msg.Click(CARD_TOP))
        assertTrue(state.expanded.isEmpty())
    }
}
