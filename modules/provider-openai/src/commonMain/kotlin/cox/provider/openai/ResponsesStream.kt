package cox.provider.openai

import cox.protocol.CallId
import cox.protocol.ProviderError
import cox.protocol.ProviderEvent
import cox.protocol.ProviderException
import cox.protocol.StopReason
import cox.protocol.Usage
import cox.provider.StreamMachine
import kotlinx.serialization.json.JsonElement

/**
 * The state of one `POST /responses` stream. Responses opens one `function_call` item fully before the next, even
 * for a parallel batch, and every event says what it is in its own type, so the only state is the usage.
 *
 * The call id on the wire is the vendor's string, never a ULID, so each call gets a fresh cox id; the request
 * builder sends that id back as the call's `call_id`.
 */
public class ResponsesStream : StreamMachine {
    private var usage = NO_USAGE

    // The SSE frame ordinal, for the line of a parse error.
    private var frames = 0L

    override fun feed(
        event: String?,
        data: String,
    ): List<ProviderEvent> {
        frames += 1
        val frame = parseFrame(data, frames)
        // The body's own type mirrors the SSE event name, so a frame without the `event:` line still routes.
        return when (event ?: frame.obj()?.string("type")) {
            "response.output_text.delta" -> listOf(ProviderEvent.TextDelta(known(ResponsesWire.textDelta(frame))))

            "response.output_item.added" -> itemAdded(frame)

            "response.function_call_arguments.delta" -> argumentsDelta(frame)

            "response.function_call_arguments.done" -> argumentsDone(frame)

            "response.completed" -> completed(frame)

            "error" -> throw ProviderException(mapped(known(ResponsesWire.error(frame))))

            // Lifecycle frames, content parts, done events, pings and anything new: a stray frame never fails a call.
            else -> emptyList()
        }
    }

    override fun usage(): Usage = usage

    private fun argumentsDelta(frame: JsonElement): List<ProviderEvent> =
        listOf(ProviderEvent.ToolUseInputDelta(known(ResponsesWire.argumentsDelta(frame))))

    // Nothing in it is needed, but reading it checks the frame like every other known event.
    private fun argumentsDone(frame: JsonElement): List<ProviderEvent> {
        known(ResponsesWire.argumentsDone(frame))
        return listOf(ProviderEvent.ToolUseEnd)
    }

    // A message item, or an item type this wire does not know, starts no tool call: text has its own events.
    private fun itemAdded(frame: JsonElement): List<ProviderEvent> {
        val item = known(frame.obj()?.get("item"))
        return listOfNotNull(
            ResponsesWire.functionCall(item)?.let { ProviderEvent.ToolUseStart(CallId.new(), it.name) },
        )
    }

    // Responses reports a refusal as a content part, not as a status, so every completed answer ends the turn.
    private fun completed(frame: JsonElement): List<ProviderEvent> {
        val response = known(frame.obj()?.get("response"))
        ResponsesWire.usage(response.obj()?.get("usage"))?.let { reported ->
            // OpenAI bills no separate cache write, so that counter stays 0.
            usage =
                usage.copy(
                    inputTokens = reported.input.tokens(),
                    outputTokens = reported.output.tokens(),
                    cacheReadTokens = reported.cached.tokens(),
                )
        }
        return listOf(ProviderEvent.Stop(StopReason.EndTurn))
    }

    private fun <T : Any> known(value: T?): T = value ?: throw ProviderException(ProviderError.Parse(frames))

    private fun mapped(error: ResponsesError): ProviderError {
        val code = error.code.orEmpty()
        return when {
            "rate_limit" in code -> ProviderError.RateLimited()
            "auth" in code || "api_key" in code -> ProviderError.Auth
            else -> ProviderError.BadRequest(error.message)
        }
    }
}
