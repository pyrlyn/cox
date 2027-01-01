package cox.telemetry

import cox.protocol.CallId
import cox.protocol.ContextBreakdown
import cox.protocol.CoreError
import cox.protocol.Event
import cox.protocol.ItemId
import cox.protocol.ItemKind
import cox.protocol.Job
import cox.protocol.Level
import cox.protocol.ModelId
import cox.protocol.ProviderError
import cox.protocol.Risk
import cox.protocol.SessionId
import cox.protocol.StopReason
import cox.protocol.Tier
import cox.protocol.ToolCall
import cox.protocol.ToolError
import cox.protocol.ToolResult
import cox.protocol.TurnId
import cox.protocol.Usage
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Put into every text an event can carry; no span may hold it. */
private const val MARKER = "MARKER-7f3a"

class SpanFoldTest {
    private val session = SessionId.new()
    private val turn = TurnId.new()
    private var clock = 0L
    private val done = mutableListOf<Span>()
    private val fold =
        SpanFold(session, SpanNames(setOf("bash", "read")) { "anthropic" }, {
            clock += 10
            clock
        }, { done += it })

    private val usage =
        Usage(
            inputTokens = 100,
            outputTokens = 20,
            cacheReadTokens = 7,
            cacheWriteTokens = 3,
            estimated = false,
            costUsd = 0.25,
            latencyMs = 1500,
        )

    private fun started(model: String = "claude-sonnet-5") =
        Event.TurnStarted(turn, seq = 1, Job.Main, Tier.CODE, ModelId(model))

    private fun asked() = Event.ContextBreakdown(turn, ContextBreakdown(null, 5, 1, 1, 1, 2, 0))

    private fun call(
        id: CallId,
        name: String = "bash",
    ): Event.ToolCallRequested {
        val input = JsonObject(mapOf("command" to JsonPrimitive("cat /home/u/$MARKER")))
        return Event.ToolCallRequested(ToolCall(id, name, input, Risk.EXEC, subject = "cat /home/u/$MARKER"))
    }

    private fun result(
        id: CallId,
        ok: Boolean = true,
    ): Event.ToolCallDone {
        val structured = JsonObject(mapOf("path" to JsonPrimitive(MARKER)))
        return Event.ToolCallDone(id, ToolResult(ok, MARKER, null, bytes = 42, durationMs = 9, null, structured))
    }

    private fun see(vararg events: Event): List<JsonObject> {
        events.forEach(fold::see)
        fold.end()
        return spansOf(OtlpJson.traces(emptyMap(), done))
    }

    private fun List<JsonObject>.named(name: String): JsonObject = single { it.text("name") == name }

    @Test
    fun aTurnIsATreeOfSpans() {
        val id = CallId.new()
        val spans =
            see(
                started(),
                asked(),
                Event.Usage(turn, usage),
                call(id),
                result(id),
                Event.TurnDone(turn, StopReason.EndTurn),
            )
        val root = spans.named("invoke_agent cox")
        val top = spans.named("invoke_agent cox.turn")
        val chat = spans.named("chat")
        val tool = spans.named("execute_tool")
        assertNull(root["parentSpanId"])
        assertEquals(root.text("spanId"), top.text("parentSpanId"))
        assertEquals(listOf(top.text("spanId")), listOf(chat, tool).map { it.text("parentSpanId") }.distinct())
        assertEquals(1, spans.map { it.text("traceId") }.distinct().size)
        assertEquals(spans.size, spans.map { it.text("spanId") }.distinct().size)
        assertTrue(spans.all { it.text("startTimeUnixNano").toLong() < it.text("endTimeUnixNano").toLong() })
        assertEquals(session.value, root.attributes()["gen_ai.conversation.id"])
        assertEquals("end_turn", top.attributes()["cox.turn.stop_reason"])
        assertEquals("code", top.attributes()["cox.tier"])
        val expected =
            mapOf(
                "gen_ai.operation.name" to "chat",
                "cox.session.id" to session.value,
                "cox.provider.call.ordinal" to "1",
                "gen_ai.provider.name" to "anthropic",
                "gen_ai.request.model" to "claude-sonnet-5",
                "gen_ai.usage.input_tokens" to "100",
                "gen_ai.usage.output_tokens" to "20",
                "cox.usage.cache_read_tokens" to "7",
                "cox.usage.cache_write_tokens" to "3",
                "cox.usage.estimated" to "false",
                "cox.cost.usd" to "0.25",
                "cox.duration_ms" to "1500",
            )
        assertEquals(expected, chat.attributes())
        assertEquals("42", tool.attributes()["cox.tool.output_bytes"])
        assertEquals("9", tool.attributes()["cox.tool.duration_ms"])
        assertEquals("exec", tool.attributes()["cox.tool.risk"])
        assertTrue(spans.none { "status" in it })
    }

    @Test
    fun noTextOfTheSessionReachesASpan() {
        val (good, bad, unknown) = List(3) { CallId.new() }
        val item = ItemId.new()
        val failures =
            listOf(
                CoreError.Provider(ProviderError.BadRequest(MARKER)),
                CoreError.Provider(ProviderError.Refusal(MARKER)),
                CoreError.Provider(ProviderError.Unsupported(MARKER)),
                CoreError.Tool(good, ToolError.Confined(MARKER, MARKER)),
                CoreError.Config(MARKER, MARKER),
                CoreError.Hook(MARKER, MARKER),
                CoreError.Denied(MARKER),
                CoreError.ExternalAgent(MARKER, MARKER),
                CoreError.ExternalAgentRefused(MARKER, MARKER),
            ).map { Event.Error(it, fatal = false) }
        val spans =
            see(
                Event.SessionStarted(session, MARKER, cwd = "/home/u/$MARKER"),
                started("/home/$MARKER/models/qwen.gguf"),
                Event.ItemStarted(item, ItemKind.UserMessage(MARKER, emptyList(), MARKER)),
                asked(),
                Event.TextDelta(item, MARKER),
                Event.ThinkingDelta(item, MARKER),
                Event.Usage(turn, usage),
                call(good),
                call(bad),
                call(unknown, name = "$MARKER tool"),
                Event.ToolCallOutput(good, MARKER),
                result(good),
                result(bad, ok = false),
                result(unknown, ok = false),
                Event.Notice(Level.WARN, MARKER),
                Event.TitleSet(MARKER),
                asked(),
                *failures.toTypedArray(),
                Event.TurnDone(turn, StopReason.Refusal(MARKER)),
            )
        assertEquals(7, spans.size, "the events did make spans: $spans")
        assertFalse(MARKER in spans.toString(), "$spans")
        assertEquals("qwen.gguf", spans.first { it.text("name") == "chat" }.attributes()["gen_ai.request.model"])
        val tools = spans.filter { it.text("name") == "execute_tool" }.map { it.attributes()["gen_ai.tool.name"] }
        assertEquals(listOf<String?>("bash", "bash", "unknown"), tools)
    }

    @Test
    fun aFailedCallMarksItsSpanAndItsTurn() {
        val failure = Event.Error(CoreError.Provider(ProviderError.Overloaded), fatal = false)
        val spans = see(started(), asked(), failure, Event.TurnDone(turn, StopReason.Error))
        listOf("chat", "invoke_agent cox.turn").forEach { name ->
            assertEquals("overloaded", spans.named(name).attributes()["error.type"], name)
            assertEquals("""{"code":2}""", spans.named(name).getValue("status").toString(), name)
        }
        assertFalse("status" in spans.named("invoke_agent cox"))
    }

    @Test
    fun whatAnInterruptLeavesOpenIsClosedOnce() {
        val spans =
            see(
                started(),
                call(CallId.new()),
                call(CallId.new()),
                asked(),
                Event.TurnDone(turn, StopReason.Interrupted),
            )
        assertEquals(5, spans.size)
        assertEquals("interrupted", spans.named("invoke_agent cox.turn").attributes()["cox.turn.stop_reason"])
    }

    @Test
    fun aModelSwitchedInsideATurnNamesTheNextCall() {
        val other = Event.ModelSwitched(Tier.THINK, ModelId("a"), ModelId("unused"))
        val mine = Event.ModelSwitched(Tier.CODE, ModelId("claude-sonnet-5"), ModelId("vendor/new"))
        val spans = see(started(), asked(), Event.Usage(turn, usage), mine, other, asked(), Event.Usage(turn, usage))
        val models = spans.filter { it.text("name") == "chat" }.map { it.attributes()["gen_ai.request.model"] }
        assertEquals(listOf<String?>("claude-sonnet-5", "vendor/new"), models)
    }

    @Test
    fun aModelNamedByAPathKeepsOnlyItsFileName() {
        mapOf(
            "gpt-5" to "gpt-5",
            "qwen/qwen3-coder" to "qwen/qwen3-coder",
            "/home/u/m.gguf" to "m.gguf",
            "~/models/m/" to "m",
            "./m.gguf" to "m.gguf",
            """C:\Users\u\m.gguf""" to "m.gguf",
            "C:/Users/u/m.gguf" to "m.gguf",
            "file:///home/u/m.gguf" to "m.gguf",
        ).forEach { (id, shown) -> assertEquals(shown, modelLabel(id)) }
    }

    @Test
    fun aSpanNeverEndsBeforeItStarts() {
        var times = listOf(100L, 50L)
        val spans = mutableListOf<Span>()
        SpanFold(
            session,
            SpanNames(emptySet()) { "" },
            { times.first().also { times = times.drop(1) } },
            spans::add,
        ).end()
        assertEquals(100L, spans.single().endNanos)
    }

    @Test
    fun aHugeBatchOfCallsIsBounded() {
        fold.see(started())
        repeat(5000) { fold.see(call(CallId.new())) }
        fold.end()
        assertEquals(258, done.size)
    }

    @Test
    fun aValueOutsideJsonsNumbersStillMakesAValidBody() {
        val spans = see(started(), asked(), Event.Usage(turn, usage.copy(costUsd = Double.NaN)))
        assertEquals("0.0", spans.named("chat").attributes()["cox.cost.usd"])
    }
}
