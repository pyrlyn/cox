package cox.provider.openai

import cox.models.Capabilities
import cox.protocol.ArchiveId
import cox.protocol.ArchiveRef
import cox.protocol.Content
import cox.protocol.Effort
import cox.protocol.Message
import cox.protocol.ProviderError
import cox.protocol.ProviderException
import cox.protocol.ProviderModel
import cox.protocol.Role
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChatRequestTest {
    private fun snap(name: String) = "cox_provider_openai__chat__tests__$name.snap"

    private fun JsonObject.messages(): JsonArray = getValue("messages").jsonArray

    @Test
    fun aPlainTextRequestMatchesTheSnapshot() {
        val request = base("qwen3-coder").copy(messages = listOf(userText("read a.rs")))
        assertMatchesSnapshot(snap("chat_request_plain_text"), ChatRequest.body(request))
    }

    @Test
    fun aToolRoundTripMatchesTheSnapshot() {
        val request =
            base("qwen3-coder").copy(
                messages =
                    listOf(
                        userText("read both files"),
                        Message(
                            Role.ASSISTANT,
                            listOf(
                                Content.ToolUse(call(1), "read", path("a.rs")),
                                Content.ToolUse(call(2), "read", path("b.rs")),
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
            )
        val body = ChatRequest.body(request)
        val dumped = body.toString()
        assertTrue("\"tool_calls\"" in dumped)
        assertTrue("\"tool_call_id\"" in dumped)
        assertTrue("Error: no such file" in dumped)
        assertMatchesSnapshot(snap("chat_request_tool_roundtrip"), body)
    }

    @Test
    fun aSignedThinkingBlockIsUnsupported() {
        val thinking = Content.Thinking("signed elsewhere", "sig")
        val request = base("qwen3-coder").copy(messages = listOf(Message(Role.ASSISTANT, listOf(thinking))))
        val failure = assertFailsWith<ProviderException> { ChatRequest.body(request) }
        assertIs<ProviderError.Unsupported>(failure.error)
    }

    @Test
    fun aToolCallsSignatureIsReplayedOnThatCallAlone() {
        val request =
            base("gemini-3.8-flash").copy(
                messages =
                    listOf(
                        userText("read both files"),
                        Message(
                            Role.ASSISTANT,
                            listOf(
                                Content.Thinking("", "sig-a"),
                                Content.ToolUse(call(1), "read", path("a.rs")),
                                Content.ToolUse(call(2), "read", path("b.rs")),
                            ),
                        ),
                    ),
            )
        val body = ChatRequest.body(request)
        val calls =
            body
                .messages()[2]
                .jsonObject
                .getValue("tool_calls")
                .jsonArray
        val extra = calls[0].jsonObject.getValue("extra_content").jsonObject
        assertEquals(JsonPrimitive("sig-a"), extra.getValue("google").jsonObject["thought_signature"])
        assertNull(calls[1].jsonObject["extra_content"])
        assertMatchesSnapshot(snap("chat_request_replays_signature_on_its_tool_call"), body)
    }

    @Test
    fun aSignatureNotBeforeAToolCallIsUnsupported() {
        val content = listOf(Content.Thinking("", "sig-a"), Content.Text("no call follows"))
        val request = base("gemini-3.8-flash").copy(messages = listOf(Message(Role.ASSISTANT, content)))
        val failure = assertFailsWith<ProviderException> { ChatRequest.body(request) }
        assertIs<ProviderError.Unsupported>(failure.error)
    }

    @Test
    fun anUnsignedThinkingBlockIsDropped() {
        val content = listOf(Content.Thinking("thought, never signed"), Content.Text("here is the answer"))
        val request = base("qwen3-coder").copy(messages = listOf(Message(Role.ASSISTANT, content)))
        val last =
            ChatRequest
                .body(request)
                .messages()
                .last()
                .jsonObject
        assertEquals(JsonPrimitive("here is the answer"), last["content"])
    }

    @Test
    fun aPointerIsRenderedAsText() {
        val pointer =
            Content.Pointer(
                ArchiveRef(ArchiveId("01ARZ3NDEKTSV4RRFFQ69G5FB0"), bytes = 91_000),
                "bash cargo test: 91000 bytes, exit 0",
            )
        val request =
            base(
                "qwen3-coder",
            ).copy(messages = listOf(Message(Role.USER, listOf(pointer, Content.Text("now fix it")))))
        val content =
            ChatRequest
                .body(request)
                .messages()
                .last()
                .jsonObject
                .getValue("content")
                .jsonPrimitive.content
        assertTrue("[archived:" in content)
        assertTrue("now fix it" in content)
    }

    @Test
    fun stopSequencesAreSent() {
        val body = ChatRequest.body(base("qwen3-coder").copy(stopSequences = listOf("```")))
        assertEquals(JsonArray(listOf(JsonPrimitive("```"))), body["stop"])
    }

    @Test
    fun reasoningEffortIsSentOnlyWhenTheRowDeclaresIt() {
        val request = base("gpt-5.1").copy(effort = Effort.MEDIUM)
        assertNull(ChatRequest.body(request, Capabilities())["reasoning_effort"])
        val declared = ChatRequest.body(request, Capabilities(reasoningEffortParam = true))
        assertEquals(JsonPrimitive("medium"), declared["reasoning_effort"])
    }

    @Test
    fun imagesAreRefusedForAModelDeclaredTextOnly() {
        val image = Content.Image("image/png", "iVBORw0KGgo=")
        val request =
            base(
                "qwen3-coder",
            ).copy(messages = listOf(Message(Role.USER, listOf(image, Content.Text("what is this?")))))
        val textOnly = Capabilities.declaredBy(ProviderModel("qwen3-coder", images = false))

        val failure = assertFailsWith<ProviderException> { ChatRequest.body(request, textOnly) }
        val feature = assertIs<ProviderError.Unsupported>(failure.error).feature
        assertTrue(feature.startsWith("image input"), feature)
        assertTrue("qwen3-coder" in feature, feature)

        val parts =
            ChatRequest
                .body(request)
                .messages()[1]
                .jsonObject
                .getValue("content")
                .jsonArray
        assertEquals(JsonPrimitive("image_url"), parts[1].jsonObject["type"])
        assertEquals(JsonPrimitive("what is this?"), parts[0].jsonObject["text"])

        val textAlone = request.copy(messages = listOf(Message(Role.USER, listOf(Content.Text("what is this?")))))
        ChatRequest.body(textAlone, textOnly)
    }

    @Test
    fun toolResultsComeBeforeTheTextOfTheSameMessage() {
        val content = listOf(Content.Text("and then?"), Content.ToolResult(call(1), "done", isError = false))
        val messages =
            ChatRequest
                .body(
                    base("qwen3-coder").copy(messages = listOf(Message(Role.USER, content))),
                ).messages()
        assertEquals(
            listOf("system", "tool", "user"),
            messages.map {
                it.jsonObject
                    .getValue("role")
                    .jsonPrimitive.content
            },
        )
    }

    @Test
    fun anEmptyMessageStillGoesOutAsEmptyContent() {
        val messages =
            ChatRequest
                .body(
                    base("qwen3-coder").copy(messages = listOf(Message(Role.ASSISTANT, emptyList()))),
                ).messages()
        assertEquals(JsonPrimitive(""), messages.last().jsonObject["content"])
    }

    // This API caches prefixes by itself: the breakpoints of the core must never leak Anthropic's mark into the body.
    @Test
    fun breakpointsNeverReachTheWire() {
        val request = base("gpt-5").copy(messages = listOf(userText("one"), userText("two")))
        val body = ChatRequest.body(request.copy(cacheBreakpoints = listOf(1, 2, 3)))
        assertEquals(ChatRequest.body(request).toString(), body.toString())
        assertFalse("cache_control" in body.toString())
    }
}
