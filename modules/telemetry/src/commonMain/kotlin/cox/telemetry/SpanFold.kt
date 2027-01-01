package cox.telemetry

import cox.protocol.CallId
import cox.protocol.Event
import cox.protocol.ModelId
import cox.protocol.SessionId
import cox.protocol.Tier
import kotlinx.serialization.json.JsonObject

/** The names a session's spans may carry besides cox's own words. */
public class SpanNames(
    /** The tools the session offers. The model writes the name of a call, so any other name is not repeated. */
    public val tools: Set<String>,
    /** What the provider of a tier is called. */
    public val provider: (Tier) -> String,
)

/**
 * Folds one session's events into spans: the session, its turns, and under a turn each provider call and tool call.
 * The names and keys are the archive's, which follow OpenTelemetry's GenAI conventions.
 *
 * Only counts, times, costs, cox's own words and [SpanNames] reach a span. A prompt, an answer, a tool's input, subject
 * and output, a path, the working directory and the text of an error are never read here, so there is nothing to
 * filter out later.
 *
 * A call's span runs from its event to the event that records it. For a tool that includes the wait for an approval and
 * for the rest of its batch; `cox.tool.duration_ms` is how long the tool itself ran.
 *
 * Not thread-safe: the session offers its events one at a time.
 */
internal class SpanFold(
    private val session: SessionId,
    private val names: SpanNames,
    now: () -> Long,
    out: (Span) -> Unit,
) {
    private val spans = Tracer(now, out)
    private val agent =
        operation("invoke_agent") +
            mapOf(
                "gen_ai.agent.name" to SpanValue.text("cox"),
                "gen_ai.conversation.id" to SpanValue.text(session.value),
            )
    private val root = spans.open("invoke_agent cox", parent = null, agent)
    private var turn: OpenSpan? = null
    private var chat: OpenSpan? = null
    private var tier: Tier? = null
    private var model: ModelId? = null
    private var calls = 0L
    private val tools = LinkedHashMap<CallId, OpenSpan>()

    fun see(event: Event) {
        when (event) {
            is Event.TurnStarted -> startTurn(event)
            is Event.ModelSwitched -> if (event.tier == tier) model = event.to
            is Event.ContextBreakdown -> startChat()
            is Event.Usage -> endChat(event.usage)
            is Event.ToolCallRequested -> startTool(event)
            is Event.ToolCallDone -> endTool(event)
            is Event.Error -> fail(errorLabel(event.error))
            is Event.TurnDone -> endTurn(stopLabel(event.stop))
            else -> Unit
        }
    }

    /** Closes what is still open, the session last. */
    fun end() {
        endTurn(stop = null)
        spans.close(root)
    }

    private fun startTurn(event: Event.TurnStarted) {
        endTurn(stop = null)
        tier = event.tier
        model = event.model
        calls = 0
        turn =
            spans.open("invoke_agent cox.turn", root, agent).also {
                it.attributes["cox.turn.id"] = SpanValue.text(event.turn.value)
                it.attributes["cox.turn.seq"] = SpanValue.count(event.seq.toLong())
                it.attributes["cox.tier"] = SpanValue.text(event.tier.name.lowercase())
            }
    }

    private fun endTurn(stop: String?) {
        // Interrupted calls have no end of their own.
        chat?.let(spans::close)
        chat = null
        tools.values.forEach(spans::close)
        tools.clear()
        val ended = turn ?: return
        if (stop != null) ended.attributes["cox.turn.stop_reason"] = SpanValue.text(stop)
        spans.close(ended)
        turn = null
    }

    private fun startChat() {
        chat?.let(spans::close)
        calls += 1
        chat =
            spans.open("chat", turn ?: root, operation("chat"), SpanKind.CLIENT).also {
                it.attributes["cox.provider.call.ordinal"] = SpanValue.count(calls)
                tier?.let { tier -> it.attributes["gen_ai.provider.name"] = SpanValue.text(names.provider(tier)) }
                model?.let { model ->
                    it.attributes["gen_ai.request.model"] = SpanValue.text(modelLabel(model.value))
                }
            }
    }

    // A call this fold did not see begin has no span to give its usage to.
    private fun endChat(usage: cox.protocol.Usage) {
        val ended = chat ?: return
        chat = null
        ended.attributes +=
            mapOf(
                "gen_ai.usage.input_tokens" to SpanValue.count(usage.inputTokens.toLong()),
                "gen_ai.usage.output_tokens" to SpanValue.count(usage.outputTokens.toLong()),
                "cox.usage.cache_read_tokens" to SpanValue.count(usage.cacheReadTokens.toLong()),
                "cox.usage.cache_write_tokens" to SpanValue.count(usage.cacheWriteTokens.toLong()),
                "cox.usage.estimated" to SpanValue.flag(usage.estimated),
                "cox.cost.usd" to SpanValue.amount(usage.costUsd),
                "cox.duration_ms" to SpanValue.count(usage.latencyMs),
            )
        spans.close(ended)
    }

    private fun startTool(event: Event.ToolCallRequested) {
        val call = event.call
        if (tools.size >= MAX_OPEN_CALLS) return
        tools[call.id] =
            spans.open("execute_tool", turn ?: root, operation("execute_tool")).also {
                it.attributes["gen_ai.tool.name"] =
                    SpanValue.text(if (call.name in names.tools) call.name else UNKNOWN_TOOL)
                it.attributes["cox.tool.risk"] = SpanValue.text(call.risk.name.lowercase())
            }
    }

    private fun endTool(event: Event.ToolCallDone) {
        val ended = tools.remove(event.callId) ?: return
        val result = event.result
        ended.attributes["cox.tool.success"] = SpanValue.flag(result.ok)
        ended.attributes["cox.tool.duration_ms"] = SpanValue.count(result.durationMs)
        ended.attributes["cox.tool.output_bytes"] = SpanValue.count(result.bytes)
        if (!result.ok) ended.fail(TOOL_ERROR)
        spans.close(ended)
    }

    // A failed provider call ends here: no usage follows it. Its turn failed with it.
    private fun fail(type: String) {
        chat?.let {
            it.fail(type)
            spans.close(it)
        }
        chat = null
        turn?.fail(type)
    }

    private fun operation(name: String): Map<String, JsonObject> =
        mapOf(
            "gen_ai.operation.name" to SpanValue.text(name),
            "cox.session.id" to SpanValue.text(session.value),
        )

    private companion object {
        const val UNKNOWN_TOOL = "unknown"

        // One answer's calls; far above any real batch, so a model that asks for thousands holds no memory here.
        const val MAX_OPEN_CALLS = 256
    }
}
