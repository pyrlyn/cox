package cox.provider.anthropic

import cox.protocol.ModelId
import cox.protocol.ProviderError
import cox.protocol.ProviderEvent
import cox.protocol.ProviderException
import cox.protocol.StopReason
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** What the stream reads out of each frame body, and which frames it refuses. */
class FramesTest {
    private fun AnthropicStream.frame(data: String): List<ProviderEvent> = feed(null, data)

    private fun assertParseError(data: String) {
        val error = assertFailsWith<ProviderException> { AnthropicStream().frame(data) }
        assertEquals(ProviderError.Parse(1), error.error)
    }

    @Test
    fun messageStartReadsModelAndUsage() {
        val stream = AnthropicStream()
        val events =
            stream.frame(
                """{"type":"message_start","message":{"id":"msg_1","model":"claude-sonnet-5",
                "usage":{"input_tokens":25,"output_tokens":1,
                "cache_creation_input_tokens":3,"cache_read_input_tokens":4}}}""",
            )
        assertEquals(listOf<ProviderEvent>(ProviderEvent.MessageStart(ModelId("claude-sonnet-5"))), events)
        val usage = stream.usage()
        assertEquals(
            listOf(25, 1, 3, 4),
            listOf(usage.inputTokens, usage.outputTokens, usage.cacheWriteTokens, usage.cacheReadTokens),
        )
    }

    @Test
    fun contentBlockStartReadsTextAndThinkingWithoutAnEvent() {
        val stream = AnthropicStream()
        assertTrue(
            stream
                .frame(
                    """{"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}""",
                ).isEmpty(),
        )
        assertTrue(
            stream
                .frame(
                    """{"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":""}}""",
                ).isEmpty(),
        )
        assertTrue(stream.frame("""{"type":"content_block_stop","index":0}""").isEmpty())
    }

    @Test
    fun contentBlockStartReadsTheToolName() {
        val events =
            AnthropicStream().frame(
                """{"type":"content_block_start","index":0,
                "content_block":{"type":"tool_use","id":"toolu_1","name":"write","input":{}}}""",
            )
        assertEquals("write", assertIs<ProviderEvent.ToolUseStart>(events.single()).name)
    }

    @Test
    fun contentBlockDeltaReadsTextThinkingAndInputJson() {
        val stream = AnthropicStream()
        assertEquals(
            listOf<ProviderEvent>(ProviderEvent.TextDelta("hi")),
            stream.frame("""{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"hi"}}"""),
        )
        assertEquals(
            listOf<ProviderEvent>(ProviderEvent.ThinkingDelta("hm")),
            stream.frame(
                """{"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"hm"}}""",
            ),
        )
        assertEquals(
            listOf<ProviderEvent>(ProviderEvent.ToolUseInputDelta("""{"a":1}""")),
            stream.frame(
                """{"type":"content_block_delta","index":0,
                "delta":{"type":"input_json_delta","partial_json":"{\"a\":1}"}}""",
            ),
        )
    }

    @Test
    fun aSignatureDeltaIsReadAndDropped() {
        val events =
            AnthropicStream().frame(
                """{"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"sig"}}""",
            )
        assertTrue(events.isEmpty())
    }

    @Test
    fun messageDeltaReadsTheStopReasonAndUsage() {
        val stream = AnthropicStream()
        val events =
            stream.frame(
                """{"type":"message_delta","delta":{"stop_reason":"end_turn","stop_sequence":null},
                "usage":{"output_tokens":8}}""",
            )
        assertEquals(listOf<ProviderEvent>(ProviderEvent.Stop(StopReason.EndTurn)), events)
        assertEquals(8, stream.usage().outputTokens)
    }

    @Test
    fun messageDeltaReadsTheRefusalDetails() {
        fun refusal(details: String): List<ProviderEvent> =
            AnthropicStream().frame(
                """{"type":"message_delta","delta":{"stop_reason":"refusal","stop_details":$details},"usage":{}}""",
            )
        assertEquals(
            listOf<ProviderEvent>(ProviderEvent.Stop(StopReason.Refusal("cyber: matched a policy classifier"))),
            refusal("""{"category":"cyber","explanation":"matched a policy classifier"}"""),
        )
        assertEquals(
            listOf<ProviderEvent>(ProviderEvent.Stop(StopReason.Refusal("cyber"))),
            refusal("""{"category":"cyber"}"""),
        )
        assertEquals(
            listOf<ProviderEvent>(ProviderEvent.Stop(StopReason.Refusal("why"))),
            refusal("""{"explanation":"why"}"""),
        )
        assertEquals(listOf<ProviderEvent>(ProviderEvent.Stop(StopReason.Refusal(""))), refusal("null"))
    }

    @Test
    fun anErrorFrameFailsTheCallWithTheMappedFailure() {
        fun error(body: String): ProviderError =
            assertFailsWith<ProviderException> { AnthropicStream().feed("error", body) }.error
        assertEquals(
            ProviderError.Overloaded,
            error("""{"type":"error","error":{"type":"overloaded_error","message":"Overloaded"}}"""),
        )
        assertEquals(
            ProviderError.RateLimited(null),
            error("""{"type":"error","error":{"type":"rate_limit_error","message":"slow"}}"""),
        )
        assertEquals(
            ProviderError.Auth,
            error("""{"type":"error","error":{"type":"authentication_error","message":"no"}}"""),
        )
        assertEquals(
            ProviderError.BadRequest("bad"),
            error("""{"type":"error","error":{"type":"invalid_request_error","message":"bad"}}"""),
        )
        assertEquals(
            ProviderError.BadRequest("Invalid request"),
            error("""{"type":"error","error":{"type":"invalid_request_error"}}"""),
        )
        // Never a parse failure: a type cox does not know, or no shape at all, still ends the call.
        assertEquals(ProviderError.Network, error("""{"type":"error","error":{"type":"some_future_error"}}"""))
        assertEquals(
            ProviderError.Network,
            error("""{"type":"error","error":{"type":"overloaded_error","message":5}}"""),
        )
        assertEquals(ProviderError.Network, error("""{"type":"error"}"""))
        assertEquals(ProviderError.Network, error("[]"))
    }

    @Test
    fun unknownFieldsOnEventBlockAndUsageAreIgnored() {
        // Every field but the model and the counters is a real one from live_tool_use.sse, or one the API added.
        val stream = AnthropicStream()
        stream.frame(
            """{
            "type":"message_start",
            "message":{
                "id":"msg_1",
                "model":"claude-sonnet-5",
                "container": null,
                "diagnostics": null,
                "usage":{
                    "input_tokens":10,
                    "output_tokens":2,
                    "service_tier":"standard",
                    "cache_creation":{"ephemeral_5m_input_tokens":0,"ephemeral_1h_input_tokens":0}
                }
            },
            "some_future_top_level_field": 42
            }""",
        )
        assertEquals(10, stream.usage().inputTokens)
    }

    @Test
    fun missingOrNullCountersLeaveWhatAnEarlierFrameSet() {
        val stream = AnthropicStream()
        stream.frame(
            """{"type":"message_start","message":{"model":"m","usage":{"input_tokens":7,
            "cache_creation_input_tokens":5,"cache_read_input_tokens":6}}}""",
        )
        stream.frame(
            """{"type":"message_delta","delta":{"stop_reason":"end_turn"},
            "usage":{"output_tokens":8,"cache_creation_input_tokens":null,"cache_read_input_tokens":null}}""",
        )
        val usage = stream.usage()
        assertEquals(
            listOf(7, 8, 5, 6),
            listOf(usage.inputTokens, usage.outputTokens, usage.cacheWriteTokens, usage.cacheReadTokens),
        )
    }

    @Test
    fun countersSaturateAndANegativeOutputDeltaIsNoCount() {
        val stream = AnthropicStream()
        stream.frame(
            """{"type":"message_start","message":{"model":"m",
            "usage":{"input_tokens":99999999999999999999,"output_tokens":3}}}""",
        )
        stream.frame("""{"type":"message_delta","delta":{},"usage":{"output_tokens":-1}}""")
        assertEquals(Int.MAX_VALUE, stream.usage().inputTokens)
        assertEquals(3, stream.usage().outputTokens)
    }

    @Test
    fun aRequiredObjectOrAMistypedFieldIsAParseError() {
        assertParseError("""{"type":"message_start"}""")
        assertParseError("""{"type":"message_start","message":{"usage":{}}}""")
        assertParseError("""{"type":"message_start","message":{"model":"m"}}""")
        assertParseError("""{"type":"message_start","message":{"model":"m","usage":{"input_tokens":-1}}}""")
        assertParseError("""{"type":"message_start","message":{"model":"m","usage":{"input_tokens":"5"}}}""")
        assertParseError("""{"type":"content_block_start","index":0}""")
        assertParseError("""{"type":"content_block_start","index":0,"content_block":{}}""")
        assertParseError("""{"type":"content_block_start","index":0,"content_block":{"type":"tool_use","name":5}}""")
        assertParseError("""{"type":"content_block_delta","index":0}""")
        assertParseError("""{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":5}}""")
        assertParseError("""{"type":"message_delta","usage":{"output_tokens":1}}""")
        assertParseError("""{"type":"message_delta","delta":{}}""")
        assertParseError("""{"type":"message_delta","delta":{"stop_details":"x"},"usage":{}}""")
    }
}
