package cox.provider.anthropic

import cox.protocol.ArchiveId
import cox.protocol.ArchiveRef
import cox.protocol.Content
import cox.protocol.CoxJson
import cox.protocol.Effort
import cox.protocol.Message
import cox.protocol.ModelId
import cox.protocol.Role
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class RequestTest {
    private fun config(thinkingModel: ModelId? = null) =
        AnthropicRequest.Config(ttl = CacheTtl.FIVE_MINUTES, fallbacks = true, thinkingModel = thinkingModel)

    /** Equal as trees, and byte for byte as the archive printed it: key order is part of the cached prefix. */
    private fun assertSnapshot(
        name: String,
        body: JsonObject,
    ) {
        val recorded = snapshot("request__tests__anthropic_request_$name")
        assertEquals(CoxJson.parseToJsonElement(recorded), body)
        assertEquals(recorded, Pretty.encodeToString(JsonElement.serializer(), body))
    }

    private fun countCacheControl(value: JsonElement): Int =
        when (value) {
            is JsonObject -> (if ("cache_control" in value) 1 else 0) + value.values.sumOf { countCacheControl(it) }
            is JsonArray -> value.sumOf { countCacheControl(it) }
            else -> 0
        }

    @Test
    fun plainTextMatchesTheRecordedBody() {
        val request = base("claude-sonnet-5").copy(messages = listOf(userText("what does cox-provider own?")))
        assertSnapshot("plain_text", AnthropicRequest.body(request, config()))
    }

    @Test
    fun anAttachedImageReachesTheWireAsABase64Block() {
        val request =
            base("claude-sonnet-5").copy(
                messages =
                    listOf(
                        Message(
                            Role.USER,
                            listOf(
                                Content.Text("what is in this screenshot?"),
                                Content.Image("image/png", "iVBORw0KGgo="),
                            ),
                        ),
                    ),
            )
        assertSnapshot("user_image", AnthropicRequest.body(request, config()))
    }

    @Test
    fun parallelToolResultsRideInOneUserMessage() {
        val request =
            base("claude-sonnet-5").copy(
                messages =
                    listOf(
                        userText("read both files"),
                        Message(
                            Role.ASSISTANT,
                            listOf(
                                Content.Text("Reading both."),
                                Content.ToolUse(call(1), "read", buildJsonObject { put("path", "a.rs") }),
                                Content.ToolUse(call(2), "read", buildJsonObject { put("path", "b.rs") }),
                            ),
                        ),
                        Message(
                            Role.USER,
                            listOf(
                                Content.ToolResult(call(1), "fn a() {}", isError = false),
                                Content.ToolResult(call(2), "no such file", isError = true),
                            ),
                        ),
                    ),
                // system[1], the end of the stable prefix, then the assistant turn and the tool-result turn.
                cacheBreakpoints = listOf(1, 4, 5),
            )
        val body = AnthropicRequest.body(request, config())
        assertEquals(3, countCacheControl(body))
        assertSnapshot("parallel_tool_results", body)
    }

    @Test
    fun afterACompactionAndAModelSwitchTheStaleThinkingIsDropped() {
        // The turn is on opus after a switch; the thinking block in history came from sonnet.
        val request =
            base("claude-opus-5").copy(
                messages =
                    listOf(
                        userText("Summary of earlier work: refactored the parser."),
                        Message(
                            Role.ASSISTANT,
                            listOf(
                                Content.Thinking("the parser is recursive descent", "sig-from-sonnet"),
                                Content.Text("Continuing."),
                            ),
                        ),
                        Message(
                            Role.USER,
                            listOf(
                                Content.Pointer(
                                    ArchiveRef(ArchiveId("01ARZ3NDEKTSV4RRFFQ69G5FB0"), 91_000),
                                    "bash cargo test: 91000 bytes, exit 0",
                                ),
                                Content.Text("now fix the failing test"),
                            ),
                        ),
                    ),
                cacheBreakpoints = listOf(1, 4),
            )
        val body = AnthropicRequest.body(request, config(ModelId("claude-sonnet-5")))
        assertFalse("sig-from-sonnet" in body.toString(), "stale thinking replayed")
        assertSnapshot("after_compaction", body)
    }

    @Test
    fun thinkingIsReplayedOnlyToTheModelThatProducedIt() {
        val thought = "a thought with \"quotes\", unicode é中 and a newline\n"
        val signature = "EqQBCkYIBxgCKkB+/sig==\u0000tail"
        val request =
            base("claude-sonnet-5").copy(
                messages = listOf(Message(Role.ASSISTANT, listOf(Content.Thinking(thought, signature)))),
            )

        val same = AnthropicRequest.body(request, config(ModelId("claude-sonnet-5")))
        assertEquals(JsonPrimitive("thinking"), same.at("messages", 0, "content", 0, "type"))
        // Byte for byte, through the wire text too.
        val reread = CoxJson.parseToJsonElement(same.toString())
        assertEquals(JsonPrimitive(thought), reread.at("messages", 0, "content", 0, "thinking"))
        assertEquals(JsonPrimitive(signature), reread.at("messages", 0, "content", 0, "signature"))

        val other = AnthropicRequest.body(request, config(ModelId("claude-opus-5")))
        assertEquals(
            JsonArray(emptyList()),
            other.at("messages", 0, "content"),
            "a block from another model is dropped",
        )

        // Unknown provenance is treated like a switch: never guess.
        val unknown = AnthropicRequest.body(request, config(null))
        assertEquals(JsonArray(emptyList()), unknown.at("messages", 0, "content"))
    }

    @Test
    fun aThinkingBlockWithoutASignatureIsNeverReplayed() {
        val request =
            base("claude-sonnet-5").copy(
                messages = listOf(Message(Role.ASSISTANT, listOf(Content.Thinking("thought", null)))),
            )
        val body = AnthropicRequest.body(request, config(ModelId("claude-sonnet-5")))
        assertEquals(JsonArray(emptyList()), body.at("messages", 0, "content"))
    }

    @Test
    fun breakpointsNeverExceedFour() {
        val request =
            base("claude-sonnet-5").copy(
                messages = (0 until 8).map { userText("turn $it") },
                // Valid indices, one on a system block that may not be cached, and one past the end.
                cacheBreakpoints = listOf(0, 1, 2, 3, 4, 5, 6, 7, 99),
            )
        val body = AnthropicRequest.body(request, config())
        assertEquals(AnthropicRequest.MAX_BREAKPOINTS, countCacheControl(body))
        // The volatile system block never gets one, whatever the caller asks.
        assertNull(body.at("system", 2, "cache_control"))
    }

    @Test
    fun breakpointPlacementFollowsTheArchiveRules() {
        val request =
            base("claude-sonnet-5").copy(
                messages =
                    listOf(
                        userText("one"),
                        // Left with no blocks once its thinking is dropped: a mark here is skipped, not counted.
                        Message(Role.ASSISTANT, listOf(Content.Thinking("t", "s"))),
                        Message(Role.USER, listOf(Content.Text("a"), Content.Text("b"))),
                    ),
                cacheBreakpoints = listOf(-1, 2, 4, 5, 5, 0, 3, 1),
            )
        val body = AnthropicRequest.body(request, config())
        // -1 is out of range, 2 the volatile system block, 4 the empty message; 5 twice takes two slots, 0 and 3
        // the last two, so 1 finds the clamp reached.
        assertNull(body.at("messages", 2, "content", 0, "cache_control"))
        assertEquals(JsonPrimitive("5m"), body.at("messages", 2, "content", 1, "cache_control", "ttl"))
        assertEquals(JsonPrimitive("ephemeral"), body.at("system", 0, "cache_control", "type"))
        assertEquals(JsonPrimitive("ephemeral"), body.at("messages", 0, "content", 0, "cache_control", "type"))
        assertNull(body.at("system", 1, "cache_control"))
        assertEquals(3, countCacheControl(body))
    }

    @Test
    fun theOneHourTtlIsWrittenIntoEveryMark() {
        val request = base("claude-sonnet-5").copy(messages = listOf(userText("hi")), cacheBreakpoints = listOf(1, 3))
        val body = AnthropicRequest.body(request, AnthropicRequest.Config(ttl = CacheTtl.ONE_HOUR))
        assertEquals(JsonPrimitive("1h"), body.at("system", 1, "cache_control", "ttl"))
        assertEquals(JsonPrimitive("1h"), body.at("messages", 0, "content", 0, "cache_control", "ttl"))
        assertNull(body["fallbacks"])
    }

    @Test
    fun mediumEffortIsSentAndAdaptiveThinkingFollowsTheModel() {
        val sonnet = AnthropicRequest.body(base("claude-sonnet-5").copy(effort = Effort.MEDIUM), config())
        assertEquals(JsonPrimitive("medium"), sonnet.at("output_config", "effort"))
        assertEquals(JsonPrimitive("adaptive"), sonnet.at("thinking", "type"))

        // Not an adaptive-thinking model: the effort still goes out, the `thinking` field does not.
        val haiku = AnthropicRequest.body(base("claude-haiku-4-5").copy(effort = Effort.MEDIUM), config())
        assertEquals(JsonPrimitive("medium"), haiku.at("output_config", "effort"))
        assertNull(haiku["thinking"])
    }

    @Test
    fun aToolResultBlockCarriesItsTypeTagFirst() {
        val request =
            base("claude-sonnet-5").copy(
                messages = listOf(Message(Role.USER, listOf(Content.ToolResult(call(1), "ok", isError = false)))),
                cacheBreakpoints = emptyList(),
            )
        val block = AnthropicRequest.body(request, config()).at("messages", 0, "content", 0)
        assertEquals(
            """{"type":"tool_result","tool_use_id":"01ARZ3NDEKTSV4RRFFQ69G5FA1","content":"ok","is_error":false}""",
            block.toString(),
        )
    }

    @Test
    fun anInputThatIsNotAnObjectAndAnUnlistedMediaTypeGoOutAsStored() {
        val request =
            base("claude-sonnet-5").copy(
                messages =
                    listOf(
                        Message(Role.ASSISTANT, listOf(Content.ToolUse(call(1), "read", JsonNull))),
                        Message(Role.USER, listOf(Content.Image("image/avif", "AAAA"))),
                    ),
                cacheBreakpoints = emptyList(),
            )
        val body = AnthropicRequest.body(request, config())
        assertEquals(JsonNull, body.at("messages", 0, "content", 0, "input"))
        assertEquals(
            """{"type":"base64","media_type":"image/avif","data":"AAAA"}""",
            body.at("messages", 1, "content", 0, "source").toString(),
        )
    }

    @Test
    fun noToolsNoSystemAndStopSequencesShapeTheBody() {
        val request = minimalRequest().copy(stopSequences = listOf("END"))
        val body = AnthropicRequest.body(request, AnthropicRequest.Config())
        assertEquals(
            listOf("model", "max_tokens", "messages", "stream", "output_config", "stop_sequences"),
            body.keys.toList(),
        )
    }
}
