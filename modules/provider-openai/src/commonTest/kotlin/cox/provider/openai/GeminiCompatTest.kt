package cox.provider.openai

import cox.protocol.Content
import cox.protocol.CoxJson
import cox.protocol.Message
import cox.protocol.ProviderEvent
import cox.protocol.ProviderId
import cox.protocol.ProviderModel
import cox.protocol.Role
import cox.provider.testkit.FakeReply
import cox.provider.testkit.FakeTransport
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals

// Gemini's OpenAI-compatible endpoint through the Chat wire: one tool round, then the answer. The signature path it
// replays is not yet checked against a recorded live response.
class GeminiCompatTest {
    @Test
    fun aTwoRoundToolLoopReplaysTheSignatureOnItsCall() =
        runTest {
            val http =
                FakeTransport(
                    FakeReply.body(ChatFixtures.files.getValue("gemini-tool-signature.sse")),
                    FakeReply.body(ChatFixtures.files.getValue("text_only.sse")),
                )
            val model = ProviderModel("gemini-3.8-flash", contextWindow = 1_000_000, reasoningEffort = true)
            val gemini =
                ChatProvider(
                    transport("https://generativelanguage.test/v1beta/openai"),
                    "test-key",
                    http,
                    OpenAiSection(ProviderId.Plugin("gemini"), listOf(model)),
                )
            val first = base("gemini-3.8-flash").copy(messages = listOf(userText("what does main.rs print?")))

            val round1 = gemini.stream(first).toList()
            assertEquals(
                8,
                round1
                    .filterIsInstance<ProviderEvent.Usage>()
                    .single()
                    .usage.cacheReadTokens,
            )
            val start = round1.filterIsInstance<ProviderEvent.ToolUseStart>().single()
            gemini.stream(first.copy(messages = first.messages + kept(round1, start))).toList()

            assertEquals(2, http.calls.size, "one request per round")
            http.calls.forEach { assertEquals("Bearer test-key", it.header("authorization")) }
            val body = CoxJson.parseToJsonElement(http.calls[1].body.orEmpty()).jsonObject
            assertEquals(JsonPrimitive("high"), body["reasoning_effort"])
            val messages = body.getValue("messages").jsonArray.map { it.jsonObject }
            val toolCall =
                messages
                    .byRole("assistant")
                    .getValue("tool_calls")
                    .jsonArray
                    .single()
                    .jsonObject
            assertEquals(JsonPrimitive("read"), toolCall.getValue("function").jsonObject["name"])
            val extra =
                toolCall
                    .getValue("extra_content")
                    .jsonObject
                    .getValue("google")
                    .jsonObject
            assertEquals(JsonPrimitive("sig-fixture"), extra["thought_signature"])
            assertEquals(JsonPrimitive(start.id.value), messages.byRole("tool")["tool_call_id"])
        }

    // What the core keeps of round 1: the signature as a signed empty thinking block right before its call, then
    // the call's result.
    private fun kept(
        round1: List<ProviderEvent>,
        start: ProviderEvent.ToolUseStart,
    ): List<Message> {
        val signature = round1.filterIsInstance<ProviderEvent.ToolUseSignature>().single().signature
        val input = CoxJson.parseToJsonElement(round1.filterIsInstance<ProviderEvent.ToolUseInputDelta>().single().text)
        val result = Content.ToolResult(start.id, "fn main() { println!(\"hello\"); }", isError = false)
        return listOf(
            Message(
                Role.ASSISTANT,
                listOf(Content.Thinking("", signature), Content.ToolUse(start.id, start.name, input)),
            ),
            Message(Role.USER, listOf(result)),
        )
    }

    private fun List<JsonObject>.byRole(role: String): JsonObject = single { it["role"] == JsonPrimitive(role) }
}
