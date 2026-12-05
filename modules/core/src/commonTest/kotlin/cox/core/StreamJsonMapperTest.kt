package cox.core

import cox.protocol.CoreError
import cox.protocol.Event
import cox.protocol.ItemKind
import cox.protocol.Level
import cox.protocol.StopReason
import cox.protocol.TurnId
import cox.sanitize.sanitize
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class StreamJsonMapperTest {
    private val turn = TurnId.new()

    private fun mapper() = StreamJsonMapper(turn, "cursor")

    @Test
    fun streamJsonAssistantLineMapsToCoxEvent() {
        val events =
            mapper().mapLine(
                """{"type":"assistant","message":{"role":"assistant","content":[{"type":"text","text":"Hello "},""" +
                    """{"type":"text","text":"there"}]},"session_id":"s1","timestamp_ms":1}""",
            )
        assertEquals(2, events.size, "$events")
        val started = assertIs<Event.ItemStarted>(events[0])
        assertEquals(ItemKind.AssistantMessage("Hello there"), started.kind)
        assertEquals(Event.ItemDone(started.item), events[1])
    }

    @Test
    fun streamJsonToolCallStartedAndCompletedPairMapToOneItem() {
        val mapper = mapper()
        val events =
            mapper.mapLine(
                """{"type":"tool_call","subtype":"started","call_id":"c1",""" +
                    """"tool_call":{"readToolCall":{"args":{"path":"a.rs"}}},"session_id":"s1"}""",
            ) +
                mapper.mapLine(
                    """{"type":"tool_call","subtype":"completed","call_id":"c1",""" +
                        """"tool_call":{"readToolCall":{"args":{"path":"a.rs"},"result":"fn main() {}"}},""" +
                        """"session_id":"s1"}""",
                )
        assertEquals(5, events.size, "$events")
        val started = assertIs<Event.ItemStarted>(events[0])
        val call = assertIs<ItemKind.ToolCall>(started.kind).call
        assertEquals("read", call.name)
        assertEquals(JsonPrimitive("a.rs"), (call.input as JsonObject)["path"])
        assertEquals(Event.ToolCallRequested(call), events[1])
        assertEquals(Event.ToolCallOutput(call.id, "fn main() {}"), events[2])
        val done = assertIs<Event.ToolCallDone>(events[3])
        assertEquals(call.id, done.callId)
        assertTrue(done.result.ok)
        assertEquals("fn main() {}", done.result.visible)
        assertEquals(Event.ItemDone(started.item), events[4])
    }

    @Test
    fun completedWithoutStartedIsStillOneWholeItem() {
        val events =
            mapper().mapLine(
                """{"type":"tool_call","subtype":"completed","call_id":"c9",""" +
                    """"tool_call":{"shellToolCall":{"args":{"command":"ls"},"result":{"exit":0}}}}""",
            )
        assertEquals(
            listOf(
                "ItemStarted",
                "ToolCallRequested",
                "ToolCallOutput",
                "ToolCallDone",
                "ItemDone",
            ),
            events.map {
                it::class.simpleName
            },
        )
        assertEquals("""{"exit":0}""", assertIs<Event.ToolCallOutput>(events[2]).delta)
    }

    @Test
    fun unrecognisedStreamJsonLineBecomesASanitizedNotice() {
        val mapper = mapper()
        for (line in listOf("\u001b[2Jnot json", """{"type":"mystery"}""")) {
            val events = mapper.mapLine(line)
            assertEquals(1, events.size, "$events")
            val notice = assertIs<Event.Notice>(events[0])
            assertEquals(Level.WARN, notice.level)
            assertFalse('\u001b' in notice.text, notice.text)
            assertTrue(notice.text.endsWith(sanitize(line)), notice.text)
        }
        // Fail-open: the run goes on after a line it did not know.
        val next =
            mapper.mapLine(
                """{"type":"assistant","message":{"role":"assistant","content":[{"type":"text","text":"ok"}]}}""",
            )
        assertIs<Event.ItemStarted>(next.first())
    }

    @Test
    fun longUnrecognisedLineIsQuotedCut() {
        val text = mapper().mapLine("x".repeat(500)).single().let { assertIs<Event.Notice>(it).text }
        assertTrue(text.endsWith("x".repeat(200) + "…"), text)
    }

    @Test
    fun streamJsonErrorResultIsAnExternalAgentError() {
        val mapper = mapper()
        assertEquals(
            emptyList(),
            mapper.mapLine(
                """{"type":"user","message":{"role":"user","content":[{"type":"text","text":"hi"}]},""" +
                    """"session_id":"s1"}""",
            ),
        )
        val ok =
            mapper.mapLine(
                """{"type":"result","subtype":"success","duration_ms":5,"duration_api_ms":4,"is_error":false,""" +
                    """"result":"done","session_id":"s1"}""",
            )
        assertEquals(listOf(Event.TurnDone(turn, StopReason.EndTurn)), ok)
        val failed =
            mapper.mapLine(
                """{"type":"result","subtype":"success","duration_ms":5,"duration_api_ms":4,"is_error":true,""" +
                    """"result":"quota","session_id":"s1"}""",
            )
        // Its own variant, never a provider error: the agent's failure is named as its own and never retried.
        assertEquals(
            listOf(
                Event.Error(CoreError.ExternalAgent("cursor", "quota"), fatal = false),
                Event.TurnDone(turn, StopReason.Error),
            ),
            failed,
        )
    }

    @Test
    fun initLineIsAnInfoNotice() {
        val events = mapper().mapLine("""{"type":"system","subtype":"init","model":"m","permissionMode":"default"}""")
        assertEquals(listOf(Event.Notice(Level.INFO, "external agent: model m, permission mode default")), events)
    }

    @Test
    fun blankLineMapsToNothing() {
        assertEquals(emptyList(), mapper().mapLine("   "))
    }
}
