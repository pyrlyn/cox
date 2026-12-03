package cox.provider.testkit

import cox.protocol.CallId
import cox.protocol.CoxJson
import cox.protocol.Job
import cox.protocol.ModelId
import cox.protocol.ProviderError
import cox.protocol.ProviderEvent
import cox.protocol.ProviderException
import cox.protocol.StopReason
import cox.protocol.Usage
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull

/** One scripted tool call. */
@Serializable
public data class ToolCallSpec(
    /** The tool's name. */
    public val name: String,
    /** The call's input. */
    public val input: JsonElement = JsonNull,
)

/** One provider call of a scenario: the text and the tool calls the model answers with. */
@Serializable
public data class TurnSpec(
    /** Assistant text, streamed as one delta. */
    public val text: String? = null,
    /** Tool calls, in order. */
    @SerialName("tool_calls") public val toolCalls: List<ToolCallSpec> = emptyList(),
    /** Fails the call with this message after the text and tools: a failure in the middle of a stream. */
    public val error: String? = null,
    /**
     * Reserves the turn for a request whose spoken text contains this. Sessions that share one provider take
     * turns in the order they ask, so a scenario that needs one particular subagent to get one particular answer
     * marks it.
     */
    @SerialName("when_contains") public val whenContains: String? = null,
    /** Answers with the names of the tools the request offered, sorted, one per line, instead of [text]. */
    @SerialName("echo_tools") public val echoTools: Boolean = false,
    /**
     * Reserves the turn for requests of one job. A title request is answered only by a turn reserved for it, so
     * a scenario written without one keeps its order.
     */
    public val job: Job? = null,
    /** Reserves the turn for a request with this text in a system block. */
    @SerialName("when_system_contains") public val whenSystemContains: String? = null,
)

/**
 * A scenario: one [TurnSpec] per provider call, in the order a test expects them. The scenario is the test's
 * statement of how many calls its turn makes; a provider that runs out of turns fails instead of improvising.
 */
@Serializable
public data class Scenario(
    public val turn: List<TurnSpec> = emptyList(),
) {
    public companion object {
        /** Reads a scenario from its JSON form. */
        public fun parse(json: String): Scenario =
            try {
                CoxJson.decodeFromString(serializer(), json)
            } catch (failure: IllegalArgumentException) {
                val error = ProviderError.BadRequest("invalid scripted scenario: ${failure.message}")
                throw ProviderException(error, failure)
            }
    }
}

/**
 * The events of one scripted call, in wire order. A provider reports a normal end even after tool use: tool use
 * shows in the tool events, not in the stop reason. A turn with an [TurnSpec.error] ends on the error, with no
 * stop and no usage.
 */
public fun eventsFor(
    turn: TurnSpec,
    model: ModelId,
    usage: Usage,
): List<ProviderEvent> =
    buildList {
        add(ProviderEvent.MessageStart(model))
        turn.text?.let { add(ProviderEvent.TextDelta(it)) }
        for (call in turn.toolCalls) {
            add(ProviderEvent.ToolUseStart(CallId.new(), call.name))
            add(ProviderEvent.ToolUseInputDelta(call.input.toString()))
            add(ProviderEvent.ToolUseEnd)
        }
        if (turn.error != null) {
            add(ProviderEvent.Error(ProviderError.BadRequest(turn.error)))
        } else {
            add(ProviderEvent.Stop(StopReason.EndTurn))
            add(ProviderEvent.Usage(usage))
        }
    }
