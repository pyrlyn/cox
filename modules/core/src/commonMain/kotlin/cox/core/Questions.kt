package cox.core

import cox.protocol.CallId
import cox.protocol.Event
import cox.protocol.Level
import cox.protocol.Relay
import cox.protocol.Source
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
    ): String? = ask(call, question, options, source = null)

    /** [ask] for [source], when it is not the model who asks. */
    suspend fun ask(
        call: CallId,
        question: String,
        options: List<String>,
        source: Source?,
    ): String? {
        val reply = CompletableDeferred<String?>()
        live.dial { questions[call] = reply }
        try {
            live.emit(Event.QuestionAsked(call, question, options, source))
            return reply.await()
        } finally {
            // An interrupted call or a cancelled asker asks nothing any more: a late answer finds no question.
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

/**
 * Asks the person [question] for [asker], someone who is not the model (`mcp:<server>`), and waits for the answer;
 * `null` means they dismissed it. It is raised the way `ask_user` raises its own, so a surface answers both alike, and
 * it needs no running turn. Cancelling the caller withdraws it.
 */
public suspend fun Session.ask(
    asker: String,
    question: String,
    options: List<String>,
): String? = Questions(live).ask(CallId.new(), question, options, Source(id, asker))
