package cox.provider.openai

import cox.protocol.ProviderError
import cox.protocol.ProviderEvent
import cox.protocol.ProviderException
import cox.protocol.StopReason
import cox.protocol.Usage
import cox.provider.StreamMachine
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

/**
 * The state of one `POST /chat/completions` stream. Chat names no SSE events: every frame is typed by its shape.
 * An `error` envelope is an error, a frame with `choices` is a delta, and the choice-less frame that
 * `stream_options.include_usage` adds at the end only updates the counters.
 *
 * Reasoning arrives as `reasoning_content` (DeepSeek, Qwen, vLLM, OpenRouter) and becomes thinking. Tool calls are
 * held until their batch ends; a body that ends without a `finish_reason` leaves them for [finish].
 */
public class ChatStream : StreamMachine {
    private val calls = ToolCallBatch()
    private var usage = NO_USAGE

    // The SSE frame ordinal, for the line of a parse error.
    private var frames = 0L

    override fun feed(
        event: String?,
        data: String,
    ): List<ProviderEvent> {
        frames += 1
        // OpenAI-style servers end with a sentinel that is not JSON; the end of the body, not it, ends the turn.
        val frame = if (data.trim() == DONE) null else parseFrame(data, frames).obj()
        return frame?.let(::read).orEmpty()
    }

    override fun usage(): Usage = usage

    /** The calls a body left open by ending without a `finish_reason`; empty after a normal batch. */
    override fun finish(): List<ProviderEvent> = buildList { calls.flush(this) }

    private fun read(frame: JsonObject): List<ProviderEvent> {
        frame["error"]?.takeUnless { it == JsonNull }?.let { throw ProviderException(ChatErrors.map(it)) }
        val events = mutableListOf<ProviderEvent>()
        (frame["choices"] as? JsonArray)?.firstOrNull()?.obj()?.let { choice(it, events) }
        // Usage can ride on any frame, the last one or inline; whatever arrives last wins, field by field.
        frame["usage"].obj()?.let(::applyUsage)
        return events
    }

    private fun choice(
        choice: JsonObject,
        events: MutableList<ProviderEvent>,
    ) {
        choice["delta"].obj()?.let { delta ->
            delta.string("reasoning_content")?.takeIf { it.isNotEmpty() }?.let {
                events +=
                    ProviderEvent.ThinkingDelta(it)
            }
            delta.string("content")?.takeIf { it.isNotEmpty() }?.let { events += ProviderEvent.TextDelta(it) }
            (delta["tool_calls"] as? JsonArray)?.forEach { calls.add(it, frames) }
        }
        choice.string("finish_reason")?.let { reason ->
            calls.flush(events)
            events += ProviderEvent.Stop(stopFor(reason))
        }
    }

    // A provider only ever reports a normal end or a refusal: `tool_calls`, `length` and unknown reasons all end
    // the turn, and the core sees tool use from the calls it was sent.
    private fun stopFor(reason: String): StopReason =
        if (reason == CONTENT_FILTER) StopReason.Refusal(CONTENT_FILTER) else StopReason.EndTurn

    // Only what the frame carries is overwritten. Ollama sends no cached count, OpenRouter does; Chat bills no
    // cache write.
    private fun applyUsage(reported: JsonObject) {
        reported.count("prompt_tokens")?.let { usage = usage.copy(inputTokens = it.tokens()) }
        reported.count("completion_tokens")?.let { usage = usage.copy(outputTokens = it.tokens()) }
        reported["prompt_tokens_details"].obj()?.count("cached_tokens")?.let {
            usage = usage.copy(cacheReadTokens = it.tokens())
        }
    }

    private companion object {
        const val DONE = "[DONE]"
        const val CONTENT_FILTER = "content_filter"
    }
}

/** An `error` envelope inside a Chat stream, read the way the gateways that speak Chat phrase it. */
internal object ChatErrors {
    fun map(error: JsonElement): ProviderError {
        val fields = error.obj()
        val message = fields?.string("message").orEmpty()
        val kind = fields?.string("type").orEmpty()
        val lower = message.lowercase()
        return when {
            "rate limit" in message || "rate_limit" in kind -> ProviderError.RateLimited()
            "auth" in kind || "api key" in lower || "unauthorized" in lower -> ProviderError.Auth
            else -> ProviderError.BadRequest(message)
        }
    }
}
