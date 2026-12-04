package cox.tui

import cox.protocol.PermissionMode
import cox.protocol.SandboxMode
import tessera.terminal.FocusEvent
import tessera.terminal.KeyCode
import tessera.terminal.KeyEvent
import tessera.terminal.KeyEventKind
import tessera.terminal.PasteEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What the loop hands the app, and the app it runs. */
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

    /** The real app on the loop: the empty composer's hints draw, and a second `Ctrl+C` quits and restores. */
    @Test
    fun theAppDrawsItsHintsAndQuitsOnASecondCtrlC() {
        val state = State(PermissionMode.DEFAULT, SandboxMode.WORKSPACE_WRITE, TERMINAL_COLUMNS)
        val sent = mutableListOf<Cmd>()
        val terminal = runLoop(settings, CoxApp(state) { sent += it }, listOf(ctrlC, ctrlC))
        assertTrue("Enter send" in terminal.output, terminal.output)
        assertFalse(terminal.started)
        assertEquals(emptyList(), sent)
    }
}
