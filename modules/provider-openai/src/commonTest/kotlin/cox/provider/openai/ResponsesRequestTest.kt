package cox.provider.openai

import cox.protocol.ArchiveId
import cox.protocol.ArchiveRef
import cox.protocol.Content
import cox.protocol.Effort
import cox.protocol.Message
import cox.protocol.ProviderError
import cox.protocol.ProviderException
import cox.protocol.Role
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ResponsesRequestTest {
    private fun snap(name: String) = "cox_provider_openai__responses__tests__$name.snap"

    @Test
    fun aPlainTextRequestMatchesTheSnapshot() {
        val request = base("gpt-5.1").copy(messages = listOf(userText("what does cox-provider own?")))
        assertMatchesSnapshot(snap("responses_request_plain_text"), ResponsesRequest.body(request))
    }

    @Test
    fun anAttachedImageReachesTheWireAsInputImage() {
        val image = Content.Image("image/png", "iVBORw0KGgo=")
        val message = Message(Role.USER, listOf(Content.Text("what is in this screenshot?"), image))
        val request = base("gpt-5.1").copy(messages = listOf(message))
        assertMatchesSnapshot(snap("responses_request_user_image"), ResponsesRequest.body(request))
    }

    @Test
    fun parallelToolCallsAndTheirResultsBecomeFlatItems() {
        val request =
            base("gpt-5.1").copy(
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
        val body = ResponsesRequest.body(request)
        val dumped = body.toString()
        assertTrue("\"function_call\"" in dumped)
        assertTrue("\"function_call_output\"" in dumped)
        assertTrue("Error: no such file" in dumped)
        assertMatchesSnapshot(snap("responses_request_parallel_tool_calls"), body)
    }

    @Test
    fun aPointerIsSentAsItsSummaryAndArchiveId() {
        val pointer =
            Content.Pointer(
                ArchiveRef(ArchiveId("01ARZ3NDEKTSV4RRFFQ69G5FB0"), bytes = 91_000),
                "bash cargo test: 91000 bytes, exit 0",
            )
        val message = Message(Role.USER, listOf(pointer, Content.Text("now fix the failing test")))
        val request = base("gpt-5.1").copy(messages = listOf(message))
        assertMatchesSnapshot(snap("responses_request_pointer_and_compaction_summary"), ResponsesRequest.body(request))
    }

    @Test
    fun aSignedThinkingBlockIsUnsupportedNotDroppedSilently() {
        val thinking = Content.Thinking("the parser is recursive descent", "sig-from-another-provider")
        val request = base("gpt-5.1").copy(messages = listOf(Message(Role.ASSISTANT, listOf(thinking))))
        val failure = assertFailsWith<ProviderException> { ResponsesRequest.body(request) }
        assertIs<ProviderError.Unsupported>(failure.error)
    }

    @Test
    fun anUnsignedThinkingBlockIsDroppedSilently() {
        val thinking = Content.Thinking("thought, never signed")
        val request = base("gpt-5.1").copy(messages = listOf(Message(Role.ASSISTANT, listOf(thinking))))
        assertEquals(JsonArray(emptyList()), ResponsesRequest.body(request)["input"])
    }

    @Test
    fun xhighEffortMapsToReasoningEffort() {
        val body = ResponsesRequest.body(base("gpt-5.1").copy(effort = Effort.XHIGH))
        assertEquals(JsonPrimitive("xhigh"), body.getValue("reasoning").jsonObject["effort"])
    }

    @Test
    fun mediumEffortIsSentAsMedium() {
        val body = ResponsesRequest.body(base("gpt-5.1").copy(effort = Effort.MEDIUM))
        assertEquals(JsonPrimitive("medium"), body.getValue("reasoning").jsonObject["effort"])
    }

    // This API caches prefixes by itself: the breakpoints of the core must never leak Anthropic's mark into the body.
    @Test
    fun breakpointsNeverReachTheWire() {
        val request = base("gpt-5").copy(messages = listOf(userText("one"), userText("two")))
        val body = ResponsesRequest.body(request.copy(cacheBreakpoints = listOf(1, 2, 3)))
        assertEquals(ResponsesRequest.body(request).toString(), body.toString())
        assertFalse("cache_control" in body.toString())
    }
}
