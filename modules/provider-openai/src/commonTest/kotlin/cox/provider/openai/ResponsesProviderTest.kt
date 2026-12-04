package cox.provider.openai

import cox.protocol.ProviderError
import cox.protocol.ProviderEvent
import cox.protocol.ProviderException
import cox.protocol.ProviderId
import cox.protocol.ProviderModel
import cox.protocol.StopReason
import cox.provider.testkit.FakeReply
import cox.provider.testkit.FakeTransport
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ResponsesProviderTest {
    private fun provider(
        http: FakeTransport,
        apiKey: String? = null,
        models: List<ProviderModel> = emptyList(),
        maxRetries: Int = 4,
    ) = ResponsesProvider(
        transport("https://api.openai.test/v1/").copy(maxRetries = maxRetries),
        apiKey,
        http,
        OpenAiSection(ProviderId.OpenAi, models, contextWindow = 400_000),
    )

    @Test
    fun aToolCallTurnCompletesOverHttpWithTheBearerTheKeyImplies() =
        runTest {
            val http =
                FakeTransport(FakeReply.body(ResponsesFixtures.files.getValue("one_tool_call.sse"), chunkBytes = 7))
            val request = base("gpt-5.1").copy(messages = listOf(userText("read a.rs")))
            val events = provider(http, apiKey = "sk-test").stream(request).toList()

            val sent = http.calls.single()
            assertEquals("https://api.openai.test/v1/responses", sent.url)
            assertEquals("Bearer sk-test", sent.header("authorization"))
            assertEquals("application/json", sent.header("content-type"))
            assertEquals(ResponsesRequest.body(request).toString(), sent.body)
            assertTrue(events.any { it is ProviderEvent.ToolUseStart })
            assertTrue(ProviderEvent.Stop(StopReason.EndTurn) in events)
            val usage = (events.last() as ProviderEvent.Usage).usage
            assertEquals(512, usage.inputTokens)
            assertEquals(24, usage.outputTokens)
            assertEquals(50, usage.cacheReadTokens)
        }

    @Test
    fun aKeylessSectionSendsNoAuthorization() =
        runTest {
            val http = FakeTransport(FakeReply.body(ResponsesFixtures.files.getValue("text_only.sse")))
            provider(http).stream(base("gpt-5.1")).toList()
            assertNull(http.calls.single().header("authorization"))
        }

    @Test
    fun contextForPrefersTheListedModel() {
        val listed = provider(FakeTransport(), models = listOf(ProviderModel("gpt-5.5", contextWindow = 1_050_000)))
        assertEquals(1_050_000, listed.contextFor("gpt-5.5"))
        assertEquals(400_000, listed.contextFor("gpt-unknown"))
        assertEquals(1_050_000, listed.capabilities.maxContext)
        assertEquals(400_000, provider(FakeTransport()).capabilities.maxContext)
    }

    @Test
    fun theRetryPolicyComesFromTheSection() {
        assertEquals(4, provider(FakeTransport()).retry.maxRetries)
    }

    @Test
    fun overloadedWithZeroMaxRetriesMakesOneAttempt() =
        runTest {
            val http = FakeTransport(FakeReply.error(529), FakeReply.error(529))
            val stream = provider(http, maxRetries = 0).stream(base("gpt-5.1").copy(messages = listOf(userText("hi"))))
            val failure = assertFailsWith<ProviderException> { stream.toList() }
            assertEquals(ProviderError.Overloaded, failure.error)
            assertEquals(1, http.calls.size)
        }

    @Test
    fun theWireReportsItsSectionAndTakesImages() {
        val wire = provider(FakeTransport())
        assertEquals(ProviderId.OpenAi, wire.id)
        assertTrue(wire.acceptsImages(cox.protocol.ModelId("gpt-5.1")))
    }

    @Test
    fun countTokensIsUnsupported() =
        runTest {
            val failure = assertFailsWith<ProviderException> { provider(FakeTransport()).countTokens(base("gpt-5.1")) }
            assertEquals(ProviderError.Unsupported("count_tokens"), failure.error)
        }
}
