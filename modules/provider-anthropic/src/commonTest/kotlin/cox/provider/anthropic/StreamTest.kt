package cox.provider.anthropic

import cox.protocol.CoxJson
import cox.protocol.ModelId
import cox.protocol.ProviderError
import cox.protocol.ProviderEvent
import cox.protocol.ProviderException
import cox.protocol.StopReason
import cox.provider.replay
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class StreamTest {
    /** A fixture through the same frame path the live client uses, ids normalized, usage last. */
    private fun run(name: String): List<ProviderEvent> = normalizeToolIds(AnthropicStream().replay(sse(name)))

    private fun assertSnapshot(
        name: String,
        events: List<ProviderEvent>,
    ) = assertEquals(
        CoxJson.parseToJsonElement(snapshot("stream__tests__anthropic_stream_$name")),
        eventsJson(events),
    )

    @Test
    fun everyRecordedStreamGivesTheEventsTheArchiveRecorded() {
        val names =
            SseFixtures.files.keys
                .map { it.removeSuffix(".sse") }
                .filter { it != "live_tool_use" }
        assertEquals(setOf("text_only", "one_tool_call", "parallel_tool_calls", "refusal", "max_tokens"), names.toSet())
        names.forEach { assertSnapshot(it, run(it)) }
    }

    @Test
    fun textOnly() = assertSnapshot("text_only", run("text_only"))

    @Test
    fun oneToolCall() = assertSnapshot("one_tool_call", run("one_tool_call"))

    @Test
    fun parallelToolCallsAreTwoBlocks() {
        val events = run("parallel_tool_calls")
        assertEquals(2, events.count { it is ProviderEvent.ToolUseStart }, "expected two parallel tool_use blocks")
        assertSnapshot("parallel_tool_calls", events)
    }

    @Test
    fun aToolBlockStopEndsTheCall() {
        // A real claude-sonnet-5 stream for "Create hello.txt containing exactly: hi" with one `write` tool.
        val events = run("live_tool_use")
        val lastDelta = events.indexOfLast { it is ProviderEvent.ToolUseInputDelta }
        assertTrue(lastDelta >= 0, "tool input deltas")
        assertEquals(ProviderEvent.ToolUseEnd, events[lastDelta + 1])
        val input = events.filterIsInstance<ProviderEvent.ToolUseInputDelta>().joinToString("") { it.text }
        assertEquals(
            buildJsonObject {
                put("path", "hello.txt")
                put("content", "hi")
            },
            CoxJson.parseToJsonElement(input),
        )
    }

    @Test
    fun aRefusalStopsWithItsCategoryAndExplanation() {
        val events = run("refusal")
        assertIs<ProviderEvent.Usage>(events.last())
        assertTrue(events.any { it is ProviderEvent.Stop && it.stop is StopReason.Refusal })
        assertSnapshot("refusal", events)
    }

    @Test
    fun maxTokensEndsTheTurn() {
        // A provider only stops with EndTurn or Refusal: core decides a continuation from the usage.
        val events = run("max_tokens")
        assertTrue(events.contains(ProviderEvent.Stop(StopReason.EndTurn)))
        assertSnapshot("max_tokens", events)
    }

    @Test
    fun malformedJsonIsAParseErrorAtItsFrame() {
        val stream = AnthropicStream()
        val error = assertFailsWith<ProviderException> { stream.feed("message_start", "{not json") }
        assertEquals(ProviderError.Parse(1), error.error)

        val later = AnthropicStream()
        later.feed("ping", "{}")
        later.feed("some_future_event", "{}")
        assertEquals(ProviderError.Parse(3), assertFailsWith<ProviderException> { later.feed("ping", "[") }.error)
    }

    @Test
    fun unknownFieldsAndBlockTypesAreIgnored() {
        val stream = AnthropicStream()
        val start =
            stream.feed(
                "message_start",
                """{"type":"message_start","message":{"model":"claude-sonnet-5",
                    "container":null,"usage":{"input_tokens":5}},"some_future_top_level_field":1}""",
            )
        assertEquals(listOf<ProviderEvent>(ProviderEvent.MessageStart(ModelId("claude-sonnet-5"))), start)

        val block =
            stream.feed(
                "content_block_start",
                """{"type":"content_block_start","index":0,
                    "content_block":{"type":"some_future_block","extra":true}}""",
            )
        assertTrue(block.isEmpty())
        // The unknown block closed nothing that was open, so its stop must not end a tool call.
        assertTrue(stream.feed("content_block_stop", """{"type":"content_block_stop","index":0}""").isEmpty())
        val delta =
            stream.feed(
                "content_block_delta",
                """{"type":"content_block_delta","index":0,"delta":{"type":"some_future_delta"}}""",
            )
        assertTrue(delta.isEmpty())
    }

    @Test
    fun anUnknownEventIsIgnoredNotFatal() {
        assertTrue(AnthropicStream().feed("some_future_event", "{}").isEmpty())
    }

    @Test
    fun aFrameWithoutAnEventNameIsRoutedByItsType() {
        val events = AnthropicStream().feed(null, """{"type":"message_start","message":{"model":"m","usage":{}}}""")
        assertEquals(listOf<ProviderEvent>(ProviderEvent.MessageStart(ModelId("m"))), events)
    }
}
