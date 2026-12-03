package cox.provider.openai

import cox.protocol.CoxJson
import cox.protocol.ProviderError
import cox.protocol.ProviderEvent
import cox.protocol.ProviderException
import cox.provider.parseSse
import cox.provider.replay
import kotlinx.serialization.json.JsonElement
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ResponsesStreamTest {
    private fun run(fixture: String): List<ProviderEvent> =
        normalized(ResponsesStream().replay(ResponsesFixtures.files.getValue("$fixture.sse")))

    private fun snap(name: String) = "cox_provider_openai__responses__tests__$name.snap"

    // One data payload of a recorded stream, by its position among the frames.
    private fun frame(
        fixture: String,
        index: Int,
    ): JsonElement = CoxJson.parseToJsonElement(parseSse(ResponsesFixtures.files.getValue("$fixture.sse"))[index].data)

    @Test
    fun aTextOnlyStreamMatchesTheSnapshot() {
        assertMatchesSnapshot(snap("responses_stream_text_only"), eventsJson(run("text_only")))
    }

    @Test
    fun aToolCallStreamMatchesTheSnapshot() {
        assertMatchesSnapshot(snap("responses_stream_one_tool_call"), eventsJson(run("one_tool_call")))
    }

    @Test
    fun parallelFunctionCallsEachStartACall() {
        val events = run("parallel_tool_calls")
        assertEquals(2, events.count { it is ProviderEvent.ToolUseStart }, "expected two parallel function_call items")
        assertMatchesSnapshot(snap("responses_stream_parallel_tool_calls"), eventsJson(events))
    }

    @Test
    fun usageReadsTheCachedTokens() {
        val usage = run("one_tool_call").filterIsInstance<ProviderEvent.Usage>().single().usage
        assertEquals(50, usage.cacheReadTokens)
    }

    @Test
    fun malformedJsonIsAParseErrorAtItsFrame() {
        val failure =
            assertFailsWith<ProviderException> { ResponsesStream().feed("response.output_text.delta", "{not json") }
        assertEquals(ProviderError.Parse(1), failure.error)
    }

    @Test
    fun theParseErrorNamesTheFrameItHappenedIn() {
        val stream = ResponsesStream()
        stream.feed("response.created", "{}")
        val failure = assertFailsWith<ProviderException> { stream.feed("response.output_text.delta", "{}") }
        assertEquals(ProviderError.Parse(2), failure.error)
    }

    @Test
    fun anUnknownEventIsIgnoredNotFatal() {
        assertTrue(ResponsesStream().feed("response.some_future_event", "{}").isEmpty())
    }

    @Test
    fun anUnknownFieldOnAKnownEventIsIgnored() {
        val data =
            """{"type":"response.output_text.delta","sequence_number":0,"item_id":"msg_001","output_index":0,""" +
                """"content_index":0,"delta":"hi","future_field":{"nested":true}}"""
        assertEquals(listOf(ProviderEvent.TextDelta("hi")), ResponsesStream().feed("response.output_text.delta", data))
    }

    @Test
    fun aFrameWithoutAnEventLineIsRoutedByItsType() {
        val data =
            """{"type":"response.function_call_arguments.delta","sequence_number":2,"item_id":"fc",""" +
                """"output_index":0,"delta":"{}"}"""
        assertEquals(listOf(ProviderEvent.ToolUseInputDelta("{}")), ResponsesStream().feed(null, data))
    }

    @Test
    fun aRateLimitErrorFrameFailsTheCallAsRateLimited() {
        val failure = assertFailsWith<ProviderException> { ResponsesStream().feed("error", RATE_LIMIT_FRAME) }
        assertEquals(ProviderError.RateLimited(), failure.error)
    }

    @Test
    fun anOtherErrorFrameKeepsTheVendorMessage() {
        val data = """{"type":"error","sequence_number":0,"code":"server_error","message":"boom","param":null}"""
        val failure = assertFailsWith<ProviderException> { ResponsesStream().feed("error", data) }
        assertEquals(ProviderError.BadRequest("boom"), failure.error)
    }

    @Test
    fun anAddedFunctionCallItemReadsFromTheFixture() {
        val item = assertNotNull(frame("one_tool_call", 1).obj()?.get("item"))
        assertEquals(FunctionCallItem(name = "read", callId = "call_ReadA1B2C3"), ResponsesWire.functionCall(item))
    }

    @Test
    fun anAddedMessageItemIsNotAFunctionCall() {
        val item = assertNotNull(frame("text_only", 2).obj()?.get("item"))
        assertNull(ResponsesWire.functionCall(item))
    }

    @Test
    fun anArgumentsDeltaReadsFromTheFixture() {
        assertEquals("{\"path\":", ResponsesWire.argumentsDelta(frame("one_tool_call", 2)))
    }

    @Test
    fun anArgumentsDoneReadsFromTheFixture() {
        assertEquals(
            ArgumentsDone("read", "{\"path\":\"a.rs\"}"),
            ResponsesWire.argumentsDone(frame("one_tool_call", 4)),
        )
    }

    @Test
    fun anOutputTextDeltaReadsFromTheFixture() {
        assertEquals("cox-provider owns ", ResponsesWire.textDelta(frame("text_only", 4)))
    }

    @Test
    fun usageReadsFromTheCompletedFrame() {
        val response = frame("one_tool_call", 6).obj()?.get("response")
        assertEquals(
            ResponsesUsage(input = 512, output = 24, cached = 50),
            ResponsesWire.usage(response.obj()?.get("usage")),
        )
    }

    @Test
    fun aPartialUsageObjectIsNoUsage() {
        assertNull(ResponsesWire.usage(CoxJson.parseToJsonElement("""{"input_tokens":5}""")))
    }

    @Test
    fun anErrorEventReadsItsRateLimitCode() {
        assertEquals(
            ResponsesError("rate_limit_exceeded", "too many requests"),
            ResponsesWire.error(CoxJson.parseToJsonElement(RATE_LIMIT_FRAME)),
        )
    }

    private companion object {
        // No recorded stream carries an error frame; this follows the documented shape.
        const val RATE_LIMIT_FRAME =
            """{"type":"error","sequence_number":0,"code":"rate_limit_exceeded",""" +
                """"message":"too many requests","param":null}"""
    }
}
