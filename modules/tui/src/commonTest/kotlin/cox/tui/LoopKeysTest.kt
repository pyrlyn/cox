package cox.tui

import cox.protocol.Event
import cox.protocol.Level
import cox.protocol.Submission
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LoopKeysTest {
    /** `/loop`'s timer submits directly, not through the queue, once idle and due; earlier ticks are silent. */
    @Test
    fun loopSubmitsWhenDueAndIdle() {
        val state = fresh()
        typeCommand(state, "/loop 1s go")
        assertNotNull(state.activeLoop)
        repeat(9) { assertEquals(emptyList(), update(state, Msg.Tick)) }
        assertEquals(
            listOf(Cmd.Submit(Submission.UserTurn("go", emptyList(), confirmThink = false))),
            update(state, Msg.Tick),
        )
    }

    /** `/loop stop` and an idle empty-composer `Esc` both end a loop; `Esc` takes it before Esc-Esc's rewind. */
    @Test
    fun loopStopAndEscBothEndALoop() {
        val state = fresh()
        typeCommand(state, "/loop 1h go")
        assertNotNull(state.activeLoop)
        typeCommand(state, "/loop stop")
        assertNull(state.activeLoop)
        typeCommand(state, "/loop 1h go")
        assertEquals(emptyList(), press(state, KeyCode.Named.Esc))
        assertNull(state.activeLoop)
        assertNull(state.escArmed, "the stop consumed the Esc, not the Esc-Esc timer")
    }

    /** Once the loop's own spend reaches its budget, the next tick stops it instead of firing a turn. */
    @Test
    fun loopStopsItselfWhenItsBudgetIsSpent() {
        val state = fresh()
        typeCommand(state, "/loop 1s go --budget 1.00")
        state.status.costUsd = 1.0
        assertEquals(emptyList(), update(state, Msg.Tick))
        assertNull(state.activeLoop)
    }

    /** `Ctrl+B` backgrounds the pending bash card, and is a no-op with none. */
    @Test
    fun ctrlBBackgroundsThePendingBashCard() {
        val state = fresh()
        state.status.busy = true
        val ctrlB = Key.char("b", Modifier.Ctrl)
        assertEquals(emptyList(), press(state, ctrlB))
        val call = bashCall("sleep 5")
        session(state, Event.ToolCallRequested(call))
        assertEquals(listOf(Cmd.Submit(Submission.Background(call.id))), press(state, ctrlB))
    }

    /** `y` copies the last cell over OSC 52, says so where the terminal has none, and types while composing. */
    @Test
    fun yCopiesTheLastCell() {
        val state = fresh()
        state.caps = Caps(osc52 = true)
        state.transcript += Cell.Notice(Level.INFO, "cell text")
        assertEquals(listOf(Cmd.Copy("cell text")), press(state, Key.char("y")))

        val unsupported = fresh()
        unsupported.transcript += Cell.Notice(Level.INFO, "cell text")
        assertEquals(emptyList(), press(unsupported, Key.char("y")))
        assertTrue(
            unsupported.transcript
                .last()
                .text
                .contains("does not support OSC 52"),
        )

        val typing = fresh()
        typing.caps = Caps(osc52 = true)
        typing.composer.insert("yak")
        assertEquals(emptyList(), press(typing, Key.char("y")))
        assertEquals("yaky", typing.composer.text)
    }

    /** `Shift+Y` joins every cell still held; nothing held is a no-op, not a notice about an empty clipboard. */
    @Test
    fun shiftYCopiesTheWholeTranscript() {
        val state = fresh()
        state.caps = Caps(osc52 = true)
        state.transcript += Cell.Notice(Level.INFO, "one")
        state.transcript += Cell.Notice(Level.INFO, "two")
        assertEquals(listOf(Cmd.Copy("one\n\ntwo")), press(state, Key.char("Y", Modifier.Shift)))
        val empty = fresh()
        empty.caps = Caps(osc52 = true)
        assertEquals(emptyList(), press(empty, Key.char("Y", Modifier.Shift)))
    }

    /** `?` on an empty composer opens the help overlay, `Esc` closes it, and after text `?` is a character. */
    @Test
    fun questionMarkOpensHelpOnlyOnAnEmptyComposer() {
        val state = fresh()
        press(state, Key.char("?"))
        assertEquals(Modal.Help, state.modal)
        press(state, KeyCode.Named.Esc)
        assertNull(state.modal)
        press(state, Key.char("a"))
        press(state, Key.char("?"))
        assertNull(state.modal)
        assertEquals("a?", state.composer.text)
    }

    @Test
    fun ctrlCTwiceQuitsWhenIdleAndInterruptsWhenBusy() {
        val state = fresh()
        val ctrlC = Key.char("c", Modifier.Ctrl)
        assertEquals(emptyList(), press(state, ctrlC))
        assertTrue(state.ctrlCArmed)
        type(state, "x")
        assertTrue(!state.ctrlCArmed, "any other key disarms")
        press(state, ctrlC)
        assertEquals(listOf<Cmd>(Cmd.Quit), press(state, ctrlC))
        state.status.busy = true
        assertEquals(listOf<Cmd>(Cmd.Submit(Submission.Interrupt)), press(state, ctrlC))
        assertEquals(listOf<Cmd>(Cmd.Submit(Submission.Interrupt)), press(state, KeyCode.Named.Esc))
    }
}
