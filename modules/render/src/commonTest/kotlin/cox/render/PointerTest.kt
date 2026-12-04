package cox.render

import kotlin.test.Test
import kotlin.test.assertEquals

class PointerTest {
    private val all = Interaction(clickable = true, selectable = true, pressed = true, blocked = true)

    @Test
    fun blockedWinsOverPressedAndClickable() {
        assertEquals(Pointer.NotAllowed, Pointer.of(all))
    }

    @Test
    fun pressedWinsOverClickable() {
        assertEquals(Pointer.Default, Pointer.of(all.copy(blocked = false)))
    }

    @Test
    fun clickableWinsOverSelectable() {
        assertEquals(Pointer.Action, Pointer.of(all.copy(blocked = false, pressed = false)))
    }

    @Test
    fun selectableAloneGivesText() {
        assertEquals(Pointer.Text, Pointer.of(Interaction(selectable = true)))
    }

    @Test
    fun nothingSetGivesDefault() {
        assertEquals(Pointer.Default, Pointer.of(Interaction()))
    }

    @Test
    fun everyPointerHasItsCssName() {
        val names =
            listOf(
                Pointer.Default to "default",
                Pointer.Action to "pointer",
                Pointer.Text to "text",
                Pointer.NotAllowed to "not-allowed",
                Pointer.Resize(Edge.VERTICAL) to "ns-resize",
                Pointer.Resize(Edge.HORIZONTAL) to "ew-resize",
            )
        for ((p, name) in names) assertEquals(name, p.cssName)
    }
}
