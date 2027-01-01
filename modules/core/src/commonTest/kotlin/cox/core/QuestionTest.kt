package cox.core

import cox.protocol.CallId
import cox.protocol.Event
import cox.protocol.Level
import cox.protocol.ProviderEvent
import cox.protocol.Source
import cox.protocol.StopReason
import cox.protocol.Submission
import cox.tools.Answers
import cox.tools.AskUserTool
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `ask_user` over the event stream: the question is an event and the answer a submission, so a driver with no
 * side channel answers it and the rollout keeps both.
 */
class QuestionTest {
    private fun asks(): Staged =
        Staged(
            {
                emit(ProviderEvent.ToolUseStart(CallId.new(), "ask_user"))
                emit(ProviderEvent.ToolUseInputDelta("""{"question":"which env?","options":["staging","prod"]}"""))
                emit(ProviderEvent.ToolUseEnd)
                emit(usage())
            },
            { say("done") },
        )

    private suspend fun asking(): Opened = open(asks(), tools = listOf(AskUserTool(Answers.Surface)))

    @Test
    fun questionIsAskedAndAnsweredOverTheStreamAndBothReachTheRollout() =
        runTest {
            val opened = asking()
            val session = opened.session
            val running = turn(session, "go")

            val asked = session.events.until { it is Event.QuestionAsked }.last() as Event.QuestionAsked
            session.submit(Submission.Answer(asked.callId, "staging"))
            session.events.drain()
            running.join()

            assertEquals(listOf("staging", "prod"), asked.options)
            val rollout = opened.store.rolloutRead(session.id).events
            val recorded = rollout.filterIsInstance<Event.QuestionAsked>().single()
            assertEquals("which env?", recorded.question)
            val result = rollout.filterIsInstance<Event.ToolCallDone>().single { it.callId == recorded.callId }.result
            assertTrue(result.ok)
            assertEquals("staging", result.visible)
        }

    @Test
    fun aDismissedQuestionFailsTheCallAndTheTurnGoesOn() =
        runTest {
            val opened = asking()
            val running = turn(opened.session, "go")

            val asked =
                opened.session.events
                    .until { it is Event.QuestionAsked }
                    .last() as Event.QuestionAsked
            opened.session.submit(Submission.Answer(asked.callId, text = null))
            val events = opened.session.events.drain()
            running.join()

            assertEquals(listOf(false to "denied: the question was dismissed without an answer"), toolResults(events))
            assertEquals(StopReason.EndTurn, stopOf(events))
        }

    @Test
    fun anAnswerWithNoQuestionPendingIsAWarningNotAnError() =
        runTest {
            val opened = open(Staged({ say("a") }))
            val call = CallId.new()

            opened.session.submit(Submission.Answer(call, "late"))

            val notice =
                opened.session.events
                    .until { it is Event.Notice }
                    .last() as Event.Notice
            assertEquals(Level.WARN, notice.level)
            assertEquals("no question pending for call $call", notice.text)
        }

    @Test
    fun anInterruptWithdrawsTheQuestion() =
        runTest {
            val opened = asking()
            val session = opened.session
            val running = turn(session, "go")

            val asked = session.events.until { it is Event.QuestionAsked }.last() as Event.QuestionAsked
            session.interrupt()
            val events = session.events.drain()
            running.join()
            session.submit(Submission.Answer(asked.callId, "staging"))
            val late = session.events.until { it is Event.Notice }.last() as Event.Notice

            assertEquals(StopReason.Interrupted, stopOf(events))
            assertFalse(toolResults(events).single().first, "the call did not get an answer")
            assertTrue(late.text.startsWith("no question pending"), late.text)
        }

    /** An MCP server asks through the session itself, with no call and no turn of its own. */
    @Test
    fun someoneElseAsksInTheirOwnNameOutsideATurn() =
        runTest {
            val opened = open(Staged({ say("a") }))
            val session = opened.session
            val answer = async { session.ask("mcp:forms", "your name?", listOf("Ada")) }

            val asked = session.events.until { it is Event.QuestionAsked }.last() as Event.QuestionAsked
            session.submit(Submission.Answer(asked.callId, "Ada"))

            assertEquals("Ada", answer.await())
            assertEquals(Source(session.id, "mcp:forms"), asked.source)
            assertTrue(asked in opened.store.rolloutRead(session.id).events)
        }

    @Test
    fun anAskerThatGoesAwayWithdrawsItsQuestion() =
        runTest {
            val session = open(Staged({ say("a") })).session
            val answer = async { session.ask("mcp:forms", "your name?", emptyList()) }

            val asked = session.events.until { it is Event.QuestionAsked }.last() as Event.QuestionAsked
            answer.cancelAndJoin()
            session.submit(Submission.Answer(asked.callId, "Ada"))

            val late = session.events.until { it is Event.Notice }.last() as Event.Notice
            assertTrue(late.text.startsWith("no question pending"), late.text)
        }
}
