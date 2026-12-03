package cox.provider.openai

import cox.protocol.ModelId
import cox.protocol.ProviderError
import cox.protocol.ProviderEvent
import cox.protocol.ProviderException
import cox.protocol.ProviderId
import cox.protocol.ProviderModel
import cox.protocol.StopReason
import cox.provider.testkit.FakeReply
import cox.provider.testkit.FakeTransport
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ChatProviderTest {
    private fun provider(
        http: FakeTransport,
        apiKey: String? = null,
        models: List<ProviderModel> = emptyList(),
        maxRetries: Int = 4,
    ) = ChatProvider(
        transport("http://localhost:11434/v1").copy(maxRetries = maxRetries),
        apiKey,
        http,
        OpenAiSection(ProviderId.Local, models, contextWindow = 32_768),
    )

    private fun fixture(name: String) = ChatFixtures.files.getValue("$name.sse")

    private suspend fun failure(
        reply: FakeReply,
        maxRetries: Int = 0,
    ): ProviderError {
        val stream = provider(FakeTransport(reply), maxRetries = maxRetries).stream(base("qwen3-coder"))
        return assertFailsWith<ProviderException> { stream.toList() }.error
    }

    @Test
    fun anOllamaShapedToolTurnCompletesWithNoAuthorizationHeader() =
        runTest {
            val http = FakeTransport(FakeReply.body(fixture("one_tool_call"), chunkBytes = 11))
            val request = base("qwen3-coder").copy(messages = listOf(userText("read a.rs")))
            val events = provider(http).stream(request).toList()

            val sent = http.calls.single()
            assertEquals("http://localhost:11434/v1/chat/completions", sent.url)
            assertEquals(null, sent.header("authorization"))
            assertTrue(events.any { it is ProviderEvent.ToolUseStart })
            // `finish_reason: "tool_calls"` is a normal end from a provider; the core sees tool use in the calls.
            assertTrue(ProviderEvent.Stop(StopReason.EndTurn) in events)
            val usage = (events.last() as ProviderEvent.Usage).usage
            assertEquals(11, usage.inputTokens)
            assertEquals(29, usage.outputTokens)
        }

    @Test
    fun anOpenRouterShapedSectionSendsItsBearer() =
        runTest {
            val http = FakeTransport(FakeReply.body(fixture("text_only")))
            val events = provider(http, apiKey = "sk-or-test").stream(base("qwen3-coder")).toList()
            assertEquals("Bearer sk-or-test", http.calls.single().header("authorization"))
            assertTrue(ProviderEvent.Stop(StopReason.EndTurn) in events)
            assertEquals(34, (events.last() as ProviderEvent.Usage).usage.outputTokens)
        }

    @Test
    fun aKeyThatCannotBeAHeaderIsAnAuthFailure() =
        runTest {
            val http = FakeTransport(FakeReply.body(fixture("text_only")))
            val stream = provider(http, apiKey = "sk-bad\nkey").stream(base("qwen3-coder"))
            assertEquals(ProviderError.Auth, assertFailsWith<ProviderException> { stream.toList() }.error)
            assertTrue(http.calls.isEmpty())
        }

    @Test
    fun failedStatusesMapToTheirErrors() =
        runTest {
            assertEquals(ProviderError.Auth, failure(FakeReply.error(401)))
            assertEquals(
                ProviderError.RateLimited(7),
                failure(FakeReply.error(429, headers = mapOf("retry-after" to "7"))),
            )
            val tooLong =
                """{"error":{"message":"input length exceeds context length: 40000 tokens > 32768 maximum",""" +
                    """"type":"invalid_request_error"}}"""
            assertEquals(
                ProviderError.ContextTooLong(max = 32_768, got = 40_000),
                failure(FakeReply.error(400, tooLong)),
            )
            val alternate = """{"error":{"message":"messages: role must alternate","type":"invalid_request_error"}}"""
            assertEquals(
                ProviderError.BadRequest("messages: role must alternate"),
                failure(FakeReply.error(400, alternate)),
            )
        }

    @Test
    fun theContextWindowSpansTheListedModels() {
        val listed =
            provider(FakeTransport(), models = listOf(ProviderModel("deepseek-v4-pro", contextWindow = 1_000_000)))
        assertEquals(1_000_000, listed.capabilities.maxContext)
        assertEquals(32_768, provider(FakeTransport()).capabilities.maxContext)
    }

    @Test
    fun imagesAreAcceptedOnlyWhereAModelDeclaresThem() {
        val wire =
            provider(
                FakeTransport(),
                models = listOf(ProviderModel("llava", images = true), ProviderModel("qwen3-coder")),
            )
        assertTrue(wire.acceptsImages(ModelId("llava")))
        assertFalse(wire.acceptsImages(ModelId("qwen3-coder")))
        assertFalse(wire.acceptsImages(ModelId("unlisted")))
    }

    @Test
    fun theRetryPolicyComesFromTheSection() {
        assertEquals(4, provider(FakeTransport()).retry.maxRetries)
    }

    @Test
    fun overloadedWithZeroMaxRetriesMakesOneAttempt() =
        runTest {
            val http = FakeTransport(FakeReply.error(529), FakeReply.error(529))
            val wire = provider(http, maxRetries = 0)
            val failure = assertFailsWith<ProviderException> { wire.stream(base("qwen3-coder")).toList() }
            assertEquals(ProviderError.Overloaded, failure.error)
            assertEquals(1, http.calls.size)
        }

    @Test
    fun overloadedWithTwoMaxRetriesMakesThreeAttempts() =
        runTest {
            val http = FakeTransport(*Array(4) { FakeReply.error(529) })
            val wire = provider(http, maxRetries = 2)
            val failure = assertFailsWith<ProviderException> { wire.stream(base("qwen3-coder")).toList() }
            assertEquals(ProviderError.Overloaded, failure.error)
            assertEquals(3, http.calls.size)
        }

    @Test
    fun aTransientFailureIsRetriedThenSucceeds() =
        runTest {
            val http = FakeTransport(FakeReply.error(503), FakeReply.body(fixture("text_only")))
            val events = provider(http).stream(base("qwen3-coder")).toList()
            assertEquals(2, http.calls.size)
            assertEquals(1, (events.first() as ProviderEvent.Retrying).attempt)
            assertTrue(ProviderEvent.Stop(StopReason.EndTurn) in events)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun cancellingMidStreamDropsTheConnection() =
        runTest {
            val opening = fixture("text_only").split("\n\n").take(2).joinToString("\n\n") + "\n\n"
            val http = FakeTransport(FakeReply(chunks = listOf(opening.encodeToByteArray()), hangs = true))
            val seen = mutableListOf<ProviderEvent>()
            val job = launch { provider(http).stream(base("qwen3-coder")).collect { seen += it } }
            advanceUntilIdle()
            assertEquals(listOf<ProviderEvent>(ProviderEvent.TextDelta("Cargo is")), seen)
            assertEquals(0, http.closed)
            job.cancelAndJoin()
            assertEquals(1, http.closed)
        }

    @Test
    fun callsABodyLeftOpenComeOutBeforeTheUsage() =
        runTest {
            val body = "data: $OPEN_CALL_FRAME\n\n"
            val events = provider(FakeTransport(FakeReply.body(body))).stream(base("qwen3-coder")).toList()
            assertEquals(listOf("start read", "delta {}", "end"), toolShape(events))
            assertTrue(events.last() is ProviderEvent.Usage)
        }

    @Test
    fun countTokensIsUnsupported() =
        runTest {
            val failure =
                assertFailsWith<ProviderException> { provider(FakeTransport()).countTokens(base("qwen3-coder")) }
            assertEquals(ProviderError.Unsupported("count_tokens"), failure.error)
        }
}
