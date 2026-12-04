package cox.core

import cox.protocol.CallId
import cox.protocol.Event
import cox.protocol.Level
import cox.protocol.Relay
import cox.protocol.Submission
import kotlinx.coroutines.CompletableDeferred

/**
 * The session as a tool's way to the person. A question goes out as an event and its answer comes back as a
 * submission, so a surface that has nothing but the stream can answer, and the rollout keeps both.
 */
internal class Questions(
    private val live: Live,
) : Relay {
    override suspend fun ask(
        call: CallId,
        question: String,
        options: List<String>,
    ): String? {
        val reply = CompletableDeferred<String?>()
        live.dial { questions[call] = reply }
        try {
            live.emit(Event.QuestionAsked(call, question, options))
            return reply.await()
        } finally {
            // An interrupted call asks nothing any more: a late answer finds no question.
            live.dial { questions.remove(call) }
        }
    }

    /** Hands [reply] to the call that waits for it. */
    suspend fun answer(reply: Submission.Answer) {
        val waiter = live.dial { questions.remove(reply.callId) }
        if (waiter == null) {
            live.emit(Event.Notice(Level.WARN, "no question pending for call ${reply.callId}"))
        } else {
            waiter.complete(reply.text)
        }
    }
}
