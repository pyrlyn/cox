package cox.tui

import cox.protocol.StopReason
import cox.protocol.Submission
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class QueueTest {
    private fun turn(text: String) = Cmd.Submit(Submission.UserTurn(text, emptyList(), confirmThink = false))

    /** `Enter` while a turn runs queues; each natural turn end sends the queue's head, in the order typed. */
    @Test
    fun queuedMessagesDrainInOrder() {
        val state = fresh()
        state.status.busy = true
        typeLine(state, "first")
        typeLine(state, "second")
        assertEquals(listOf("first", "second"), state.queue.toList())
        assertTrue(state.composer.isEmpty)
        assertEquals(listOf(turn("first")), session(state, turnDone()))
        assertEquals(listOf("second"), state.queue.toList())
        assertEquals(listOf(turn("second")), session(state, turnDone()))
        assertTrue(state.queue.isEmpty())
    }

    /** `Ctrl+Enter` interrupts, and once the interrupt lands the queue and the composer go as one turn. */
    @Test
    fun sendNowInterruptsAndFlushes() {
        val state = fresh()
        state.status.busy = true
        typeLine(state, "first")
        type(state, "second")
        assertEquals(listOf(Cmd.Submit(Submission.Interrupt)), press(state, KeyCode.Named.Enter, Modifier.Ctrl))
        assertTrue(state.composer.isEmpty)
        assertEquals(listOf("first", "second"), state.queue.toList())
        assertEquals(listOf(turn("first\n\nsecond")), session(state, turnDone(StopReason.Interrupted)))
        assertTrue(state.queue.isEmpty())
    }

    /** `Ctrl+U` on an empty composer takes the queue's last message back for editing. */
    @Test
    fun ctrlUUnqueuesLast() {
        val state = fresh()
        state.status.busy = true
        typeLine(state, "first")
        typeLine(state, "second")
        assertEquals(emptyList(), press(state, Key.char("u", Modifier.Ctrl)))
        assertEquals("second", state.composer.text)
        assertEquals(listOf("first"), state.queue.toList())
    }

    /** `@<agent> task` at the line's start runs that agent directly. */
    @Test
    fun atAgentNameSubmitsUserAgent() {
        val state = fresh()
        state.agentNames = listOf("explore", "reviewer")
        assertEquals(
            listOf(Cmd.Submit(Submission.UserAgent("explore", "find the router"))),
            typeAfterSigil(state, '@', "@explore find the router"),
        )
    }

    /** A file mention, an unknown name and a bare agent name with no task all stay ordinary turns. */
    @Test
    fun atFilePathStaysAUserTurn() {
        for (line in listOf("@src/main.rs explain it", "@nope do it", "@explore")) {
            val state = fresh()
            state.agentNames = listOf("explore")
            state.files = listOf("src/main.rs")
            assertEquals(listOf(turn(line)), typeAfterSigil(state, '@', line), line)
        }
    }

    @Test
    fun clearCommandEmitsCmdClear() {
        val state = fresh()
        assertEquals(listOf(Cmd.Clear), typeCommand(state, "/clear"))
    }
}
