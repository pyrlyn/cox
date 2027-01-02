package cox.core

import cox.protocol.ArchiveRef
import cox.protocol.CallId
import cox.protocol.Content
import cox.protocol.Job
import cox.protocol.Message
import cox.protocol.ProviderError
import cox.protocol.ProviderEvent
import cox.protocol.ProviderException
import cox.protocol.Request
import cox.protocol.Role
import cox.protocol.SystemBlock
import cox.protocol.Usage
import cox.protocol.UsageRow
import cox.tokens.estimate
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.toList

/** How a request for a summary ended. */
internal sealed interface Summarised {
    data class Done(
        val text: String,
    ) : Summarised

    data class Failed(
        val why: String,
    ) : Summarised

    data object Interrupted : Summarised
}

/** Asks the model of the `compact` job for a summary of a conversation. The call is in the usage ledger like any. */
internal class Summariser(
    private val live: Live,
    private val interrupt: Deferred<Unit>,
) {
    private val setup = live.setup

    suspend fun summarise(
        messages: List<Message>,
        archives: Map<CallId, ArchiveRef>,
        focus: String?,
    ): Summarised {
        val overrides = live.dial { overrides }
        return when (val routed = Router.pick(setup.config, Job.Compact, setup.tier, overrides, confirmThink = true)) {
            is Routed.Refused -> Summarised.Failed(routed.error.notice())
            is Routed.To -> ask(routed.route, messages, archives, focus)
        }
    }

    // The model of this job may have a smaller window than the one that filled the conversation. Tool calls and their
    // results are what outgrows it, so they are cut to their two ends first, and then the whole transcript is.
    private suspend fun ask(
        route: Route,
        messages: List<Message>,
        archives: Map<CallId, ArchiveRef>,
        focus: String?,
    ): Summarised {
        var answer = ask(route, focus, Transcript.of(messages, archives, Int.MAX_VALUE))
        if (answer.tooLong() != null) {
            val short = Transcript.of(messages, archives, ENDS_CHARS)
            answer = ask(route, focus, short)
            // As many characters at each end as the window has tokens, which is about half of it in all.
            answer.tooLong()?.let { answer = ask(route, focus, Transcript.clipped(short, it.max)) }
        }
        return when (answer) {
            null -> Summarised.Interrupted
            is Answer.Refused -> Summarised.Failed(answer.error.describe())
            is Answer.Said -> checked(answer.text.trim())
        }
    }

    private fun Answer?.tooLong(): ProviderError.ContextTooLong? =
        (this as? Answer.Refused)?.error as? ProviderError.ContextTooLong

    // Anything this short would drop the session's memory for nothing. The prompt names the same number.
    private fun checked(text: String): Summarised =
        if (text.length < CompactPrompt.MIN_CHARS) {
            Summarised.Failed("the summary has under ${CompactPrompt.MIN_CHARS} characters")
        } else {
            Summarised.Done(text)
        }

    private suspend fun ask(
        route: Route,
        focus: String?,
        transcript: String,
    ): Answer? {
        val request = request(route, focus, transcript)
        val asked = setup.timeSource.markNow()
        val answer = interruptible(interrupt) { stream(request) }
        if (answer is Answer.Said) {
            val usage = answer.usage ?: unreported(request, asked.elapsedNow().inWholeMilliseconds)
            setup.store.usageInsert(
                UsageRow(live.id, 0, Job.Compact, route.tier, setup.provider.id, route.model, route.effort, usage),
            )
            if (Budget.counts(route.tier, setup.config.budget.cheapCounts)) live.dial { spentUsd += usage.costUsd }
        }
        return answer
    }

    private suspend fun stream(request: Request): Answer =
        try {
            val events = setup.provider.stream(request).toList()
            val error = events.filterIsInstance<ProviderEvent.Error>().firstOrNull()?.error
            if (error != null) {
                Answer.Refused(error)
            } else {
                Answer.Said(
                    events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text },
                    events.filterIsInstance<ProviderEvent.Usage>().lastOrNull()?.usage,
                )
            }
        } catch (failure: ProviderException) {
            Answer.Refused(failure.error)
        }

    private fun request(
        route: Route,
        focus: String?,
        transcript: String,
    ): Request =
        Request(
            tier = route.tier,
            job = Job.Compact,
            model = route.model,
            system = listOf(SystemBlock(CompactPrompt.text(focus), cache = false)),
            tools = emptyList(),
            messages = listOf(Message(Role.USER, listOf(Content.Text(transcript)))),
            effort = route.effort,
            maxTokens = minOf(CompactPrompt.MAX_TOKENS, route.maxTokens),
            thinking = route.thinking,
            cacheBreakpoints = emptyList(),
            stopSequences = emptyList(),
        )

    private fun unreported(
        request: Request,
        latencyMs: Long,
    ): Usage =
        Usage(
            inputTokens = estimate(request).tokens,
            outputTokens = 0,
            cacheReadTokens = 0,
            cacheWriteTokens = 0,
            estimated = true,
            costUsd = 0.0,
            latencyMs = latencyMs,
        )

    private sealed interface Answer {
        class Said(
            val text: String,
            val usage: Usage?,
        ) : Answer

        class Refused(
            val error: ProviderError,
        ) : Answer
    }

    private companion object {
        const val ENDS_CHARS = 200
    }
}

/** What the summariser is told. */
internal object CompactPrompt {
    const val MAX_TOKENS = 2048
    const val MIN_CHARS = 500

    private val PROMPT =
        """
        You are compacting a coding session. Summarise the transcript below so the same agent can continue the work
        without it. Keep every file path, identifier, command, exact error text and number that still matters, and
        the #id of an archived output worth reading again; drop narration and anything superseded. Write at most
        $MAX_TOKENS tokens under exactly these headings; a reply under $MIN_CHARS characters is discarded and the
        session keeps its full history:

        ## Goal
        ## Decisions
        ## Files touched
        ## Open todo
        ## Errors seen
        ## Next step
        """.trimIndent()

    fun text(focus: String?): String = if (focus.isNullOrBlank()) PROMPT else "$PROMPT\n\nFocus on: $focus"
}

/** A conversation as plain text, one paragraph per block. */
internal object Transcript {
    /** [messages], each tool call and each result [clipped] to its two [ends]. */
    fun of(
        messages: List<Message>,
        archives: Map<CallId, ArchiveRef>,
        ends: Int,
    ): String =
        messages
            .flatMap { message -> message.content.mapNotNull { block(message.role, it, archives, ends) } }
            .joinToString("\n")

    private fun block(
        role: Role,
        content: Content,
        archives: Map<CallId, ArchiveRef>,
        ends: Int,
    ): String? =
        when (content) {
            is Content.Text -> {
                "${role.name.lowercase()}: ${content.text}"
            }

            is Content.ToolUse -> {
                "tool_use ${content.name} ${clipped(content.input.toString(), ends)}"
            }

            is Content.ToolResult -> {
                val tag = if (content.isError) "tool_error" else "tool_result"
                val row = archives[content.callId]?.let { " (archived #${it.id})" }.orEmpty()
                "$tag$row: ${clipped(content.content, ends)}"
            }

            is Content.Pointer -> {
                "tool_result (archived #${content.archive.id}): ${content.summary}"
            }

            is Content.Image, is Content.Thinking -> {
                null
            }
        }

    /** [text], or its first and last [ends] characters when it is longer than both. */
    fun clipped(
        text: String,
        ends: Int,
    ): String {
        val left = text.length.toLong() - ends - ends
        return if (left <= 0) text else "${text.take(ends)}\n[… $left characters left out …]\n${text.takeLast(ends)}"
    }
}
