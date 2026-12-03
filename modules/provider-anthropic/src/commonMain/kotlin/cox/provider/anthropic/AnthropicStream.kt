package cox.provider.anthropic

import cox.protocol.CallId
import cox.protocol.ModelId
import cox.protocol.ProviderError
import cox.protocol.ProviderEvent
import cox.protocol.ProviderException
import cox.protocol.StopReason
import cox.protocol.Usage
import cox.provider.StreamMachine
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Anthropic Messages SSE frames in, [ProviderEvent]s out.
 *
 * The API streams one content block from start to stop before it opens the next, parallel tool calls included,
 * so the open block is one field, not a map by index.
 *
 * Anthropic's tool ids (`toolu_...`) are not cox ids, so every tool call gets a fresh [CallId]; the request side
 * sends that same id back as both the `tool_use` id and the `tool_result` reference, and Anthropic only checks
 * that a request agrees with itself.
 *
 * A provider stops only with [StopReason.EndTurn] or [StopReason.Refusal]: `tool_use`, `max_tokens` and
 * `stop_sequence` all end the turn here, and core reads the tool events and the usage to decide what follows.
 *
 * Thinking signatures (`signature_delta`) are read and dropped: no event carries one out of the stream, so a
 * thinking block cannot be replayed from what this machine reports. Blocks and deltas of kinds cox does not act
 * on (`redacted_thinking`, server tools, kinds added later) and unknown event names are skipped, never an error.
 */
public class AnthropicStream : StreamMachine {
    private var open: Block? = null
    private var usage = Usage(0, 0, 0, 0, estimated = false, costUsd = 0.0, latencyMs = 0)

    // The frame ordinal locates a parse failure: each frame is one JSON object, so it is the closest useful line.
    private var frames = 0L

    override fun usage(): Usage = usage

    override fun feed(
        event: String?,
        data: String,
    ): List<ProviderEvent> {
        frames += 1
        val frame = Frame(frames)
        val body = frame.parse(data)
        // Anthropic always names the event, and the body's `type` says the same: falling back to it tolerates a
        // frame that lost its `event:` line.
        val kind = event ?: ((body as? JsonObject)?.get("type") as? JsonPrimitive)?.takeIf { it.isString }?.content
        return when (kind) {
            "message_start" -> messageStart(frame, body)

            "content_block_start" -> blockStart(frame, body)

            "content_block_delta" -> blockDelta(frame, body)

            // Core commits a tool call only on its end; without it the accumulated input is dropped with the turn.
            "content_block_stop" -> blockStop()

            "message_delta" -> messageDelta(frame, body)

            // Thrown, as on every wire: an error that arrives before anything else is then tried again.
            "error" -> throw ProviderException(streamError(body))

            // `ping`, `message_stop` and any event added later: a stray frame must never fail the call.
            else -> emptyList()
        }
    }

    private fun messageStart(
        frame: Frame,
        body: JsonElement,
    ): List<ProviderEvent> {
        val message = frame.required(body, "message")
        val model = frame.string(message, "model") ?: frame.fail()
        val counters = frame.required(message, "usage")
        apply(frame, counters, signedOutput = false)
        return listOf(ProviderEvent.MessageStart(ModelId(model)))
    }

    private fun blockStart(
        frame: Frame,
        body: JsonElement,
    ): List<ProviderEvent> {
        val block = frame.required(body, "content_block")
        open = Block.of(frame.string(block, "type") ?: frame.fail())
        return if (open == Block.TOOL_USE) {
            listOf(ProviderEvent.ToolUseStart(CallId.new(), frame.string(block, "name").orEmpty()))
        } else {
            emptyList()
        }
    }

    private fun blockDelta(
        frame: Frame,
        body: JsonElement,
    ): List<ProviderEvent> {
        val delta = frame.required(body, "delta")
        val event =
            when (frame.string(delta, "type") ?: frame.fail()) {
                "text_delta" -> ProviderEvent.TextDelta(frame.string(delta, "text").orEmpty())
                "thinking_delta" -> ProviderEvent.ThinkingDelta(frame.string(delta, "thinking").orEmpty())
                "input_json_delta" -> ProviderEvent.ToolUseInputDelta(frame.string(delta, "partial_json").orEmpty())
                else -> null
            }
        return listOfNotNull(event)
    }

    private fun messageDelta(
        frame: Frame,
        body: JsonElement,
    ): List<ProviderEvent> {
        val delta = frame.required(body, "delta")
        val counters = frame.required(body, "usage")
        val reason = frame.string(delta, "stop_reason")
        val detail = frame.optional(delta, "stop_details")?.let { refusalDetail(frame, it) }.orEmpty()
        apply(frame, counters, signedOutput = true)
        val stop =
            when (reason) {
                // A delta that carries only usage is not the documented shape, but ignoring it is harmless.
                null -> null

                REFUSAL -> StopReason.Refusal(detail)

                else -> StopReason.EndTurn
            }
        return listOfNotNull(stop?.let(ProviderEvent::Stop))
    }

    private fun blockStop(): List<ProviderEvent> {
        val closed = open
        open = null
        return if (closed == Block.TOOL_USE) listOf(ProviderEvent.ToolUseEnd) else emptyList()
    }

    // Only the counters a frame carries are overwritten: `message_start` brings the input and cache counts,
    // `message_delta` usually only the output, and neither may blank out what the other set.
    private fun apply(
        frame: Frame,
        counters: JsonObject,
        signedOutput: Boolean,
    ) {
        usage =
            usage.copy(
                inputTokens = frame.count(counters, "input_tokens") ?: usage.inputTokens,
                outputTokens = frame.count(counters, "output_tokens", signedOutput) ?: usage.outputTokens,
                cacheReadTokens = frame.count(counters, "cache_read_input_tokens") ?: usage.cacheReadTokens,
                cacheWriteTokens = frame.count(counters, "cache_creation_input_tokens") ?: usage.cacheWriteTokens,
            )
    }

    private enum class Block {
        TEXT,
        THINKING,
        TOOL_USE,
        ;

        companion object {
            // Any other kind is "no open block", so its deltas are skipped instead of landing in a sibling's.
            fun of(type: String): Block? =
                when (type) {
                    "text" -> TEXT
                    "thinking" -> THINKING
                    "tool_use" -> TOOL_USE
                    else -> null
                }
        }
    }

    private companion object {
        const val REFUSAL = "refusal"
    }
}

/** `category: explanation`, or whichever half is there: both are optional, and the details object may be `null`. */
private fun refusalDetail(
    frame: Frame,
    details: JsonObject,
): String = listOfNotNull(frame.string(details, "category"), frame.string(details, "explanation")).joinToString(": ")

/**
 * The failure an `error` frame reports. Unlike every other frame it is never a parse failure: an error of a type
 * cox does not know, or of no recognisable shape, still ends the call, as a network error.
 */
private fun streamError(body: JsonElement): ProviderError {
    val error = (body as? JsonObject)?.get("error") as? JsonObject
    val type = (error?.get("type") as? JsonPrimitive)?.takeIf { it.isString }?.content
    val message = error?.get("message")
    val text = (message as? JsonPrimitive)?.takeIf { it.isString }?.content
    val readable = message == null || text != null
    return when {
        error == null || !readable -> {
            ProviderError.Network
        }

        type == "overloaded_error" -> {
            ProviderError.Overloaded
        }

        type == "rate_limit_error" -> {
            ProviderError.RateLimited(retryAfter = null)
        }

        type == "invalid_request_error" -> {
            ProviderError.BadRequest(text ?: INVALID_REQUEST)
        }

        type == "authentication_error" -> {
            ProviderError.Auth
        }

        else -> {
            ProviderError.Network
        }
    }
}

// The API's own default for an `invalid_request_error` that carries no message.
private const val INVALID_REQUEST = "Invalid request"
