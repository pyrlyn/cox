package cox.provider.anthropic

import cox.protocol.CoxJson
import cox.protocol.ModelId
import cox.protocol.ProviderError
import cox.protocol.ProviderEvent
import cox.protocol.ProviderException
import cox.protocol.Transport
import cox.provider.Credentials
import cox.provider.HttpCall
import cox.provider.replay
import cox.provider.testkit.FakeReply
import cox.provider.testkit.FakeTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProviderTest {
    private fun transport(maxRetries: Int = 4) =
        Transport(baseUrl = "https://api.anthropic.com/", apiKeyEnv = "", timeoutS = 30, maxRetries = maxRetries)

    private fun provider(
        http: FakeTransport,
        apiKey: String? = "sk-test",
        options: AnthropicOptions = AnthropicOptions(maxContext = 200_000),
        maxRetries: Int = 4,
    ) = AnthropicProvider(transport(maxRetries), apiKey, http, options)

    private fun HttpCall.header(name: String): String? = headers.firstOrNull { it.name == name }?.value

    private fun fixture(): FakeReply = FakeReply.body(sse("one_tool_call"), chunkBytes = 37)

    @Test
    fun theBetaHeaderListsOnlyEnabledFeatures() =
        runTest {
            val off = FakeTransport(fixture())
            provider(off).stream(minimalRequest()).toList()
            val call = off.calls.single()
            assertNull(call.header("anthropic-beta"))
            assertEquals(AnthropicProvider.ANTHROPIC_VERSION, call.header("anthropic-version"))
            assertEquals("application/json", call.header("content-type"))
            assertNull(CoxJson.parseToJsonElement(call.body!!).at("fallbacks"))

            val on = FakeTransport(fixture())
            provider(on, options = AnthropicOptions(maxContext = 1, fallbacks = true)).stream(minimalRequest()).toList()
            assertEquals(AnthropicProvider.FALLBACKS_BETA, on.calls.single().header("anthropic-beta"))
            assertEquals("\"default\"", CoxJson.parseToJsonElement(on.calls.single().body!!).at("fallbacks").toString())
        }

    @Test
    fun theWorkspaceHeaderIsSentOnlyWhenConfigured() =
        runTest {
            val none = FakeTransport(fixture())
            provider(none).stream(minimalRequest()).toList()
            assertNull(none.calls.single().header("anthropic-workspace-id"))

            val set = FakeTransport(fixture())
            provider(
                set,
                options = AnthropicOptions(maxContext = 1, workspaceId = " wrkspc_01abc "),
            ).stream(minimalRequest()).toList()
            assertEquals("wrkspc_01abc", set.calls.single().header("anthropic-workspace-id"))

            // A bad id is a credential problem, and nothing is sent.
            val bad = FakeTransport(fixture())
            val error =
                assertFailsWith<ProviderException> {
                    provider(
                        bad,
                        options = AnthropicOptions(maxContext = 1, workspaceId = "bad\nid"),
                    ).stream(minimalRequest()).toList()
                }
            assertEquals(ProviderError.Auth, error.error)
            assertTrue(bad.calls.isEmpty())
        }

    @Test
    fun aBlankWorkspaceIdMeansUnset() =
        runTest {
            val http = FakeTransport(fixture())
            provider(
                http,
                options = AnthropicOptions(maxContext = 1, workspaceId = "  "),
            ).stream(minimalRequest()).toList()
            assertNull(http.calls.single().header("anthropic-workspace-id"))
        }

    @Test
    fun aMissingCredentialIsAnAuthErrorAndTheEnvironmentWinsOverTheKeyring() {
        val missing = Credentials(environment = { null }, keyring = { null })
        assertEquals(
            ProviderError.Auth,
            assertFailsWith<ProviderException> { missing.resolve("COX_TEST_ANTHROPIC_MISSING", "anthropic") }.error,
        )
        val fromEnvironment =
            Credentials(
                environment = { if (it == "COX_TEST_ANTHROPIC_MISSING") "sk-from-env" else null },
                keyring = { error("the keyring must not be consulted when the variable is set") },
            )
        assertEquals("sk-from-env", fromEnvironment.resolve("COX_TEST_ANTHROPIC_MISSING", "anthropic"))
    }

    @Test
    fun aRenamedKeyVariableIsTheKeySent() =
        runTest {
            val credentials =
                Credentials(environment = {
                    if (it ==
                        "MY_RENAMED_ANTHROPIC_KEY"
                    ) {
                        "sk-renamed"
                    } else {
                        null
                    }
                }, keyring = { null })
            val key = credentials.resolve("MY_RENAMED_ANTHROPIC_KEY", "anthropic")
            val http = FakeTransport(fixture())
            provider(http, apiKey = key).stream(minimalRequest()).toList()
            assertEquals("sk-renamed", http.calls.single().header("x-api-key"))
            assertTrue(
                http.calls
                    .single()
                    .headers
                    .single { it.name == "x-api-key" }
                    .sensitive,
            )
        }

    @Test
    fun capabilitiesReportTheContextWindowResolvedAtConstruction() {
        val caps = provider(FakeTransport(), options = AnthropicOptions(maxContext = 1_000_000)).capabilities
        assertEquals(1_000_000, caps.maxContext)
        assertTrue(provider(FakeTransport()).acceptsImages(ModelId("claude-sonnet-5")))
    }

    @Test
    fun countTokensIsUnsupported() =
        runTest {
            val error = assertFailsWith<ProviderException> { provider(FakeTransport()).countTokens(minimalRequest()) }
            assertIs<ProviderError.Unsupported>(error.error)
        }

    @Test
    fun aFailedStatusMapsToItsError() =
        runTest {
            suspend fun failure(reply: FakeReply): ProviderError =
                assertFailsWith<ProviderException> {
                    provider(FakeTransport(reply), maxRetries = 0).stream(minimalRequest()).toList()
                }.error
            assertEquals(ProviderError.Auth, failure(FakeReply.error(401)))
            assertEquals(
                ProviderError.RateLimited(30),
                failure(
                    FakeReply.error(
                        429,
                        headers =
                            mapOf("retry-after" to "30"),
                    ),
                ),
            )
            assertEquals(ProviderError.Overloaded, failure(FakeReply.error(503)))
            val tooLong =
                """{"type":"error","error":{"type":"invalid_request_error",
                    "message":"prompt is too long: 250000 tokens > 200000 maximum"}}"""
            assertEquals(
                ProviderError.ContextTooLong(max = 200_000, got = 250_000),
                failure(FakeReply.error(400, tooLong)),
            )
            val alternate =
                """{"type":"error","error":{"type":"invalid_request_error",
                    "message":"messages: roles must alternate"}}"""
            assertEquals(
                ProviderError.BadRequest("messages: roles must alternate"),
                failure(FakeReply.error(400, alternate)),
            )
        }

    @Test
    fun aStreamOverHttpIsTheRecordedReplay() =
        runTest {
            val http = FakeTransport(fixture())
            val events = provider(http).stream(minimalRequest()).toList()
            val want = AnthropicStream().replay(sse("one_tool_call"))
            assertEquals(normalizeToolIds(want), normalizeToolIds(withoutLatency(events)))
            val usage = assertIs<ProviderEvent.Usage>(events.last()).usage
            assertEquals(listOf(50, 100, 24), listOf(usage.cacheReadTokens, usage.cacheWriteTokens, usage.outputTokens))

            val call = http.calls.single()
            assertEquals("https://api.anthropic.com/v1/messages", call.url)
            assertEquals(HttpCall.POST, call.method)
            assertEquals(30, call.timeoutS)
            assertEquals(AnthropicRequest.body(minimalRequest(), AnthropicRequest.Config()).toString(), call.body)
        }

    @Test
    fun aKeylessClientSendsNoKeyHeader() =
        runTest {
            val http = FakeTransport(fixture())
            val events = provider(http, apiKey = null).stream(minimalRequest()).toList()
            assertNull(http.calls.single().header("x-api-key"))
            assertTrue(events.any { it is ProviderEvent.ToolUseStart })
        }

    @Test
    fun aKeyIsSentAsTheApiKeyHeader() =
        runTest {
            val http = FakeTransport(fixture())
            val events = provider(http, apiKey = "lm-test-token").stream(minimalRequest()).toList()
            assertEquals("lm-test-token", http.calls.single().header("x-api-key"))
            assertTrue(events.any { it is ProviderEvent.ToolUseStart })
        }

    @Test
    fun aKeyThatCannotBeAHeaderIsAnAuthError() =
        runTest {
            val http = FakeTransport(fixture())
            val error =
                assertFailsWith<ProviderException> {
                    provider(
                        http,
                        apiKey = "sk\ntest",
                    ).stream(minimalRequest()).toList()
                }
            assertEquals(ProviderError.Auth, error.error)
        }

    @Test
    fun twoRateLimitsBeforeAnyByteAreRetriedThenTheStreamSucceeds() =
        runTest {
            val limited = FakeReply.error(429, headers = mapOf("retry-after" to "0"))
            val http = FakeTransport(limited, limited, fixture())
            val events = provider(http).stream(minimalRequest()).toList()
            assertEquals(listOf(1, 2), events.filterIsInstance<ProviderEvent.Retrying>().map { it.attempt })
            assertTrue(events.any { it is ProviderEvent.MessageStart })
            assertEquals(24, assertIs<ProviderEvent.Usage>(events.last()).usage.outputTokens)
            assertEquals(3, http.calls.size)
        }

    @Test
    fun cancellingMidStreamDropsTheConnection() =
        runTest {
            val frame =
                "event: message_start\n" +
                    """data: {"type":"message_start","message":{"id":"m","model":"claude-sonnet-5",""" +
                    """"usage":{"input_tokens":1,"output_tokens":1}}}""" + "\n\n"
            val http = FakeTransport(FakeReply(chunks = listOf(frame.encodeToByteArray()), hangs = true))
            val first = CompletableDeferred<ProviderEvent>()
            val streaming = launch { provider(http).stream(minimalRequest()).collect { first.complete(it) } }
            assertIs<ProviderEvent.MessageStart>(first.await())
            assertEquals(0, http.closed, "the answer is still open while the stream waits")
            streaming.cancelAndJoin()
            assertTrue(streaming.isCancelled)
            assertEquals(1, http.closed)
        }
}
