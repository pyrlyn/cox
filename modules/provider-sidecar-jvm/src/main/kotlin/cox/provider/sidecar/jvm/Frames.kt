package cox.provider.sidecar.jvm

import ai.koog.prompt.streaming.StreamFrame
import cox.protocol.CallId
import cox.protocol.ModelId
import cox.protocol.ProviderEvent
import cox.protocol.StopReason
import cox.protocol.Usage
import kotlin.time.Duration

/**
 * Turns Koog's frames into cox's events, in the order the native wires emit them: the model first, the text as it
 * comes, the tool calls whole at the end of the message, then the stop, and the usage last, once [finish] knows how
 * long the call took. A tool call is held until the end because a Chat server may send a call's arguments after the
 * next call has begun; the calls are told apart by their index, as the native wire tells them apart.
 */
internal class Frames(
    private val tap: Tap,
) {
    private class Call(
        var name: String,
        val input: StringBuilder = StringBuilder(),
    )

    private var started = false
    private val calls = LinkedHashMap<Any, Call>()
    private var inputTokens = 0
    private var outputTokens = 0

    fun map(frame: StreamFrame): List<ProviderEvent> =
        buildList {
            if (!started) {
                started = true
                tap.model?.let { add(ProviderEvent.MessageStart(ModelId(it))) }
            }
            when (frame) {
                is StreamFrame.TextDelta -> {
                    frame.text.takeIf { it.isNotEmpty() }?.let { add(ProviderEvent.TextDelta(it)) }
                }

                is StreamFrame.ReasoningDelta -> {
                    frame.text?.takeIf { it.isNotEmpty() }?.let { add(ProviderEvent.ThinkingDelta(it)) }
                }

                is StreamFrame.ToolCallDelta -> {
                    delta(frame)
                }

                is StreamFrame.ToolCallComplete -> {
                    complete(frame)
                }

                is StreamFrame.End -> {
                    addAll(end(frame))
                }

                // The deltas already carried what a complete text or reasoning frame repeats.
                else -> {}
            }
        }

    /** The usage, after the stop. */
    fun finish(latency: Duration): ProviderEvent =
        ProviderEvent.Usage(
            Usage(
                inputTokens = inputTokens,
                outputTokens = outputTokens,
                cacheReadTokens = tap.cacheRead,
                cacheWriteTokens = tap.cacheWrite,
                estimated = false,
                costUsd = 0.0,
                latencyMs = latency.inWholeMilliseconds,
            ),
        )

    private fun delta(frame: StreamFrame.ToolCallDelta) {
        val call = calls.getOrPut(key(frame.index, frame.id)) { Call("") }
        if (call.name.isEmpty()) call.name = frame.name ?: tap.toolName(frame.id).orEmpty()
        frame.content?.let(call.input::append)
    }

    // A call that came whole, with no deltas before it, takes its input from here.
    private fun complete(frame: StreamFrame.ToolCallComplete) {
        val call = calls.getOrPut(key(frame.index, frame.id)) { Call(frame.name) }
        if (call.name.isEmpty()) call.name = frame.name
        if (call.input.isEmpty()) call.input.append(frame.content)
    }

    private fun end(frame: StreamFrame.End): List<ProviderEvent> {
        inputTokens = frame.metaInfo.inputTokensCount ?: 0
        outputTokens = frame.metaInfo.outputTokensCount ?: 0
        val stop =
            when (frame.finishReason) {
                REFUSAL -> StopReason.Refusal(tap.refusal.orEmpty())
                CONTENT_FILTER -> StopReason.Refusal(CONTENT_FILTER)
                else -> StopReason.EndTurn
            }
        // cox mints its own call ids, as the native wires do; the vendor's id stays inside the sidecar.
        val tools =
            calls.values.flatMap { call ->
                listOfNotNull(
                    ProviderEvent.ToolUseStart(CallId.new(), call.name),
                    call.input.takeIf { it.isNotEmpty() }?.let { ProviderEvent.ToolUseInputDelta(it.toString()) },
                    ProviderEvent.ToolUseEnd,
                )
            }
        calls.clear()
        return tools + ProviderEvent.Stop(stop)
    }

    private fun key(
        index: Int?,
        id: String?,
    ): Any = index ?: id.orEmpty()

    private companion object {
        const val REFUSAL = "refusal"
        const val CONTENT_FILTER = "content_filter"
    }
}
