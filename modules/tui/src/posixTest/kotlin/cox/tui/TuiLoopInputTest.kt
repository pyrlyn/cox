package cox.tui

import tessera.terminal.FocusEvent
import tessera.terminal.KeyCode
import tessera.terminal.KeyEvent
import tessera.terminal.KeyEventKind
import tessera.terminal.PasteEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What the loop hands the app, and the placeholder view it runs until the UI state lands. */
class TuiLoopInputTest {
    private val settings = LoopSettings(Caps(), mouse = false)

    @Test
    fun inputAndMessagesReachTheAppInOrder() {
        val app = ScriptedApp()
        val events = listOf(PasteEvent("git log"), FocusEvent(false), press("x"), ctrlC, press("never"))
        runLoop(settings, app, events, messages = listOf("event 1", "event 2"))
        val seen = app.inputs.filter { it != LoopInput.Tick }
        assertEquals(
            listOf(
                LoopInput.Paste("git log"),
                LoopInput.Message("event 1"),
                LoopInput.Message("event 2"),
                LoopInput.Focus(false),
                LoopInput.Press(Key.char("x")),
                LoopInput.Press(Key.char("c", Modifier.Ctrl)),
            ),
            seen,
        )
    }

    @Test
    fun aKeyReleaseIsNotAPress() {
        val app = ScriptedApp()
        runLoop(settings, app, listOf(KeyEvent(KeyCode.Char, "x", kind = KeyEventKind.Release), ctrlC))
        assertEquals(1, app.inputs.count { it is LoopInput.Press })
    }

    @Test
    fun thePlaceholderDrawsItsLineAndQuitsOnCtrlC() {
        val terminal = runLoop(settings, PlaceholderApp(), listOf(press("q"), ctrlC))
        assertTrue("the terminal UI is being rebuilt" in terminal.output, terminal.output)
        assertFalse(terminal.started)
        assertEquals(emptyList(), PlaceholderApp<String>().update(LoopInput.Press(Key.char("q"))))
    }
}
