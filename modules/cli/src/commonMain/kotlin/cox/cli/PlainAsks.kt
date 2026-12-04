package cox.cli

import cox.protocol.CallId
import cox.protocol.Decision
import cox.protocol.Event
import cox.protocol.Submission
import cox.sanitize.sanitize

private const val APPROVE = "approve? [1] allow [2] session [3] deny "
private const val ANSWER = "answer: "

/** A pending ask the next typed line answers. */
private sealed interface Ask {
    val call: CallId

    data class Approval(
        override val call: CallId,
    ) : Ask

    /** [from] is who asks when it is not the model: a subagent's name, or `mcp:<server>` for an MCP elicitation. */
    data class Question(
        override val call: CallId,
        val text: String,
        val options: List<String>,
        val from: String?,
    ) : Ask
}

/**
 * The approvals and questions waiting for the user, oldest first, each a numbered prompt the next typed line answers:
 * the one on screen is the oldest, and answering it shows the next.
 */
internal class PlainAsks(
    private val screen: PlainScreen,
    private val submit: suspend (Submission) -> Unit,
) {
    private val queue = ArrayDeque<Ask>()

    val isEmpty: Boolean get() = queue.isEmpty()

    fun approval(call: CallId) = push(Ask.Approval(call))

    fun question(asked: Event.QuestionAsked) =
        push(Ask.Question(asked.callId, asked.question, asked.options, asked.source?.agent))

    /**
     * The typed [line] answers the oldest ask. An approval takes 1, 2 or 3 and asks again for anything else; a
     * question takes an option's number or the answer itself, and an empty line dismisses it, which `ask_user`
     * reports as unanswered.
     */
    suspend fun answer(line: String) {
        val text = line.trim()
        when (val ask = queue.removeFirstOrNull()) {
            is Ask.Approval -> {
                val decision = decision(text)
                if (decision != null) {
                    submit(Submission.Approve(ask.call, decision))
                } else {
                    queue.addFirst(ask)
                    screen.line("notice", "type 1, 2 or 3")
                }
            }

            is Ask.Question -> {
                val picked = text.takeIf { it.all(Char::isDigit) }?.toIntOrNull()?.let { ask.options.getOrNull(it - 1) }
                submit(Submission.Answer(ask.call, (picked ?: text).ifEmpty { null }))
            }

            null -> {}
        }
        show()
    }

    /** The input ended with asks still waiting: what waits for approval is denied, questions are dismissed. */
    suspend fun cancel() {
        val left = queue.toList()
        queue.clear()
        for (ask in left) {
            val said =
                when (ask) {
                    is Ask.Approval -> Submission.Approve(ask.call, Decision.Deny("interrupted before a decision"))
                    is Ask.Question -> Submission.Answer(ask.call, null)
                }
            submit(said)
        }
    }

    /** The turn ended, and with it every ask the core held, so they are only forgotten here. */
    fun clear() = queue.clear()

    private fun push(ask: Ask) {
        queue.addLast(ask)
        if (queue.size == 1) show()
    }

    private fun show() {
        when (val ask = queue.firstOrNull()) {
            is Ask.Approval -> {
                screen.prompt(APPROVE)
            }

            is Ask.Question -> {
                val label = ask.from?.let { "question from ${sanitize(it)}" } ?: "question"
                screen.raw("$label: ${sanitize(ask.text)}")
                ask.options.forEachIndexed { i, option -> screen.raw("  [${i + 1}] ${sanitize(option)}") }
                screen.prompt(ANSWER)
            }

            null -> {}
        }
    }

    private fun decision(text: String): Decision? =
        when (text) {
            "1" -> Decision.Allow
            "2" -> Decision.AllowForSession
            "3" -> Decision.Deny("denied by the user")
            else -> null
        }
}
