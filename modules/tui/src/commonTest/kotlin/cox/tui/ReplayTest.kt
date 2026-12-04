package cox.tui

import cox.protocol.Content
import cox.protocol.Message
import cox.protocol.Role
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val THIRD_TURN = 3
private const val THIRD_TURN_AT = 2
private const val FILES = 2

/** A resumed session's cells and rewind timeline, from its history and the core's turn marks. */
class ReplayTest {
    private fun user(text: String) = Message(Role.USER, listOf(Content.Text(text)))

    private fun reply(text: String) = Message(Role.ASSISTANT, listOf(Content.Text(text)))

    private val history = listOf(user("one"), reply("did one"), user("three"), reply("did three"))

    @Test
    fun theTurnMarksBecomeRewindRowsAtTheirUserCells() {
        val state = fresh()
        Replay.seed(state, history, listOf(ResumedTurn(1, 0, 0), ResumedTurn(THIRD_TURN, THIRD_TURN_AT, FILES)))
        assertEquals(
            listOf(TurnRow(1, "one", 0, 0), TurnRow(THIRD_TURN, "three", FILES, THIRD_TURN_AT)),
            state.turns,
        )
        assertTrue(state.transcript[THIRD_TURN_AT] is Cell.User)
    }

    /** Before the marks, `/fork` refused every turn of a resumed session as unknown. */
    @Test
    fun aResumedSessionForksAtATurnFromBeforeTheResume() {
        val state = fresh()
        Replay.seed(state, history, listOf(ResumedTurn(1, 0, 0), ResumedTurn(THIRD_TURN, THIRD_TURN_AT, 0)))
        assertEquals(listOf<Cmd>(Cmd.Fork(1)), typeCommand(state, "/fork 1"))
    }

    @Test
    fun withoutMarksTheTimelineStaysEmpty() {
        val state = fresh()
        Replay.seed(state, history)
        assertEquals(emptyList(), state.turns)
        assertEquals(history.size, state.transcript.size)
    }
}
