package cox.tui

import cox.protocol.DecidedBy
import cox.protocol.Decision
import cox.protocol.Event
import cox.protocol.Submission
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/**
 * Several prompts at once. The archive put each new one in the one slot over the last, so the earlier call waited
 * for an answer nobody could give; here they wait in turn.
 */
class ModalQueueTest {
    @Test
    fun aSecondPromptWaitsForTheFirstAnswer() {
        val state = fresh()
        val first = state.askApproval()
        val second = state.askApproval(bashApproval("git push --tags"))
        val question = state.askQuestion()
        assertEquals(first, assertIs<Modal.Approval>(state.modal).call.id)
        assertEquals(listOf<Cmd>(Cmd.Submit(Submission.Approve(first, Decision.Allow))), press(state, Key.char("y")))
        assertEquals(second, assertIs<Modal.Approval>(state.modal).call.id)
        press(state, Key.char("n"))
        assertEquals(question, assertIs<Modal.Question>(state.modal).call)
        press(state, Key.char("1"))
        assertNull(state.modal)
    }

    /** The session's word on the first call, arriving after the user answered it, leaves the next prompt open. */
    @Test
    fun aDecisionClosesOnlyItsOwnPrompt() {
        val state = fresh()
        val first = state.askApproval()
        val second = state.askApproval(bashApproval("git push --tags"))
        press(state, Key.char("y"))
        session(state, Event.ApprovalDecided(first, Decision.Allow, DecidedBy.USER))
        assertEquals(second, assertIs<Modal.Approval>(state.modal).call.id)
    }

    /** An interrupt decides every waiting call: the open prompt and those behind it all go. */
    @Test
    fun anInterruptClearsTheOpenAndWaitingPrompts() {
        val state = fresh()
        val first = state.askApproval()
        val second = state.askApproval(bashApproval("git push --tags"))
        session(state, Event.ApprovalDecided(second, Decision.Deny("interrupted"), DecidedBy.USER))
        assertEquals(first, assertIs<Modal.Approval>(state.modal).call.id)
        session(state, Event.ApprovalDecided(first, Decision.Deny("interrupted"), DecidedBy.USER))
        assertNull(state.modal)
    }
}
