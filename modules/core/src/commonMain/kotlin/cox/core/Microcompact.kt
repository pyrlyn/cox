package cox.core

import cox.protocol.ArchiveRef
import cox.protocol.CallId
import cox.protocol.Content
import cox.protocol.ContextConfig
import cox.protocol.Message

/**
 * Microcompaction: the results of old tool calls become one-line markers in the request. No model is asked, and the
 * history and the rollout keep the text the model saw.
 *
 * Replacing anything early in the conversation makes the provider read the rest of it uncached once. So the old results
 * are not replaced turn by turn but together, at the start of a turn, when they free enough to be worth that. Until the
 * next such turn every request extends the one before it.
 *
 * Which turns are cleared follows from the messages alone, so a resumed session sends what the live one did.
 */
internal class Microcompact(
    context: ContextConfig,
) {
    /** The conversation as a request carries it, and how many of its first turns have their results replaced. */
    data class Cleared(
        val messages: List<Message>,
        val turns: Int,
    )

    // The running turn is never cleared, whatever the config says.
    private val kept = maxOf(context.keepTurns, context.microcompactAfterTurns, 1)

    /** Clears [messages], whose turns begin at [starts]; [archives] names the row that holds each result whole. */
    fun clear(
        messages: List<Message>,
        starts: List<Int>,
        archives: Map<CallId, ArchiveRef>,
    ): Cleared {
        if (starts.size <= kept) return Cleared(messages, 0)
        val short = messages.map { message -> message.copy(content = message.content.map { marked(it, archives) }) }
        val turns = worthwhile(Sizes(messages), Sizes(short), starts)
        val upTo = if (turns == 0) 0 else starts[turns]
        return Cleared(short.take(upTo) + messages.drop(upTo), turns)
    }

    /**
     * Plays the session forward: at the start of each turn, the turns that grew old since the last clearing are
     * cleared when that frees at least [WORTH] of what is left. Each step sees only what was there when it was taken,
     * so its outcome does not change as the conversation grows.
     */
    private fun worthwhile(
        whole: Sizes,
        short: Sizes,
        starts: List<Int>,
    ): Int {
        var cleared = 0
        for (turn in kept until starts.size) {
            val old = turn + 1 - kept
            val from = starts[cleared]
            val upTo = starts[old]
            val freed = whole.between(from, upTo) - short.between(from, upTo)
            val left = short.between(0, upTo) + whole.between(upTo, starts[turn])
            if (freed > 0 && freed * WORTH >= left) cleared = old
        }
        return cleared
    }

    // The answer stays a tool result: a wire refuses a call that the next message does not answer. A result that is
    // not archived could not be read again, and a marker longer than the result would save nothing.
    private fun marked(
        content: Content,
        archives: Map<CallId, ArchiveRef>,
    ): Content {
        val archive = (content as? Content.ToolResult)?.let { archives[it.callId] } ?: return content
        val marker = "[old result cleared; ${kib(archive.bytes)} KiB archived; expand #${archive.id}]"
        return if (utf8Bytes(marker) < utf8Bytes(content.content)) content.copy(content = marker) else content
    }

    /** The running total of the text in [messages]. */
    private class Sizes(
        messages: List<Message>,
    ) {
        private val upTo = messages.runningFold(0L) { sum, message -> sum + message.content.sumOf(::weight) }

        fun between(
            from: Int,
            to: Int,
        ): Long = upTo[to] - upTo[from]

        // Thinking is left out because a model switch drops it from the history, which must not move a past decision.
        private fun weight(content: Content): Long =
            when (content) {
                is Content.Text -> utf8Bytes(content.text)
                is Content.ToolUse -> utf8Bytes(content.input.toString())
                is Content.ToolResult -> utf8Bytes(content.content)
                is Content.Pointer -> utf8Bytes(content.summary)
                is Content.Image, is Content.Thinking -> 0
            }.toLong()
    }

    private companion object {
        // A clearing has to free one byte for every two that the provider then reads again.
        const val WORTH = 2
    }
}
