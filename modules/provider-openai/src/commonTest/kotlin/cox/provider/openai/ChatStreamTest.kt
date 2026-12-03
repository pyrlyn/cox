package cox.provider.openai

import cox.protocol.ProviderError
import cox.protocol.ProviderEvent
import cox.protocol.ProviderException
import cox.protocol.StopReason
import cox.provider.replay
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ChatStreamTest {
    private fun run(fixture: String): List<ProviderEvent> =
        normalized(ChatStream().replay(ChatFixtures.files.getValue("$fixture.sse")))

    private fun snap(name: String) = "cox_provider_openai__chat__tests__$name.snap"

    @Test
    fun aTextOnlyStreamMatchesTheSnapshot() {
        assertMatchesSnapshot(snap("chat_stream_text_only"), eventsJson(run("text_only")))
    }

    @Test
    fun aToolCallStreamMatchesTheSnapshot() {
        assertMatchesSnapshot(snap("chat_stream_one_tool_call"), eventsJson(run("one_tool_call")))
    }

    // The fixture's second chunk for index 0 arrives after index 1 started; the core commits a call only on its
    // end and a delta names no call, so each call must come out whole.
    @Test
    fun interleavedParallelCallsComeOutWholeEachEndingBeforeTheNext() {
        val events = run("parallel_tool_calls")
        assertEquals(
            listOf(
                "start read",
                """delta {"path":"a.rs"} more""",
                "end",
                "start read",
                """delta {"path":"b.rs"}""",
                "end",
                "stop",
            ),
            toolShape(events),
        )
        assertMatchesSnapshot(snap("chat_stream_parallel_tool_calls"), eventsJson(events))
    }

    @Test
    fun callsLeftOpenByABodyWithoutFinishReasonEndOnFinish() {
        val stream = ChatStream()
        assertTrue(stream.feed(null, OPEN_CALL_FRAME).isEmpty(), "buffered until the batch ends")
        val flushed = stream.finish()
        assertEquals(3, flushed.size)
        assertIs<ProviderEvent.ToolUseStart>(flushed[0])
        assertIs<ProviderEvent.ToolUseInputDelta>(flushed[1])
        assertEquals(ProviderEvent.ToolUseEnd, flushed[2])
        assertTrue(stream.finish().isEmpty(), "a flush drains the batch")
    }

    @Test
    fun aGeminiSignatureComesOutBetweenItsCallsStartAndEnd() {
        assertEquals(
            listOf("start read", "sig sig-fixture", """delta {"path":"src/main.rs"}""", "end", "stop"),
            toolShape(run("gemini-tool-signature")),
        )
    }

    @Test
    fun callsWithoutAnIndexAreSplitByWireId() {
        val stream = ChatStream()
        val chunks =
            listOf(
                """{"id":"a","function":{"name":"read","arguments":"{\"path\":"}}""",
                """{"function":{"arguments":"\"a.rs\"}"}}""",
                """{"id":"b","function":{"name":"grep","arguments":"{}"}}""",
            )
        chunks.forEach { chunk ->
            val frame = """{"choices":[{"index":0,"delta":{"tool_calls":[$chunk]}}]}"""
            assertTrue(stream.feed(null, frame).isEmpty())
        }
        assertEquals(
            listOf("start read", """delta {"path":"a.rs"}""", "end", "start grep", "delta {}", "end"),
            toolShape(stream.finish()),
        )
    }

    @Test
    fun reasoningContentBecomesThinking() {
        val events = run("reasoning")
        assertEquals(
            listOf("The user wants to read a file.", "I should use the read tool."),
            events.filterIsInstance<ProviderEvent.ThinkingDelta>().map { it.text },
        )
        assertEquals(
            listOf(ProviderEvent.TextDelta("Reading it now.")),
            events.filterIsInstance<ProviderEvent.TextDelta>(),
        )
    }

    @Test
    fun theUsageFrameIsRead() {
        val usage = run("text_only").filterIsInstance<ProviderEvent.Usage>().single().usage
        assertEquals(12, usage.inputTokens)
        assertEquals(34, usage.outputTokens)
        assertEquals(5, usage.cacheReadTokens)
    }

    @Test
    fun malformedJsonIsAParseErrorNotACrash() {
        val failure = assertFailsWith<ProviderException> { ChatStream().feed(null, "{not json") }
        assertEquals(ProviderError.Parse(1), failure.error)
    }

    @Test
    fun theDoneSentinelIsNotAParseErrorButCountsAsAFrame() {
        val stream = ChatStream()
        assertTrue(stream.feed(null, "[DONE]").isEmpty())
        val failure = assertFailsWith<ProviderException> { stream.feed(null, "{") }
        assertEquals(ProviderError.Parse(2), failure.error)
    }

    @Test
    fun anUnknownFrameIsIgnoredNotFatal() {
        assertTrue(
            ChatStream().feed(null, """{"id":"x","object":"chat.completion.chunk","some_future_field":1}""").isEmpty(),
        )
    }

    @Test
    fun aContentFilterFinishIsARefusal() {
        val events =
            ChatStream().feed(
                null,
                """{"choices":[{"index":0,"delta":{},"finish_reason":"content_filter"}]}""",
            )
        assertEquals(listOf(ProviderEvent.Stop(StopReason.Refusal("content_filter"))), events)
    }

    @Test
    fun anErrorEnvelopeFailsTheCallMappedByItsWording() {
        fun error(body: String) = assertFailsWith<ProviderException> { ChatStream().feed(null, body) }.error
        assertEquals(
            ProviderError.RateLimited(),
            error("""{"error":{"message":"slow down","type":"rate_limit_error"}}"""),
        )
        assertEquals(ProviderError.Auth, error("""{"error":{"message":"Invalid API key provided"}}"""))
        assertEquals(
            ProviderError.BadRequest("bad shape"),
            error("""{"error":{"message":"bad shape","type":"invalid"}}"""),
        )
    }

    @Test
    fun aNullErrorFieldIsNoError() {
        assertEquals(
            listOf(ProviderEvent.TextDelta("hi")),
            ChatStream().feed(null, """{"error":null,"choices":[{"delta":{"content":"hi"}}]}"""),
        )
    }

    // A server's index is untrusted: an absurd one must not make the stream allocate a call per number below it.
    @Test
    fun aToolCallIndexFarOutOfRangeIsAParseError() {
        val frame = """{"choices":[{"delta":{"tool_calls":[{"index":4000000000,"function":{"name":"read"}}]}}]}"""
        val failure = assertFailsWith<ProviderException> { ChatStream().feed(null, frame) }
        assertEquals(ProviderError.Parse(1), failure.error)
    }

    @Test
    fun aTokenCountBeyondIntSaturates() {
        val stream = ChatStream()
        stream.feed(null, """{"choices":[],"usage":{"prompt_tokens":99999999999,"completion_tokens":3}}""")
        assertEquals(Int.MAX_VALUE, stream.usage().inputTokens)
        assertEquals(3, stream.usage().outputTokens)
    }
}
