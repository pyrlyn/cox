package cox.provider.sidecar.jvm

import cox.protocol.CallId
import cox.protocol.Concurrency
import cox.protocol.Content
import cox.protocol.Message
import cox.protocol.ProviderError
import cox.protocol.ProviderException
import cox.protocol.ProviderSection
import cox.protocol.Request
import cox.protocol.Risk
import cox.protocol.Role
import cox.protocol.SystemBlock
import cox.protocol.Thinking
import cox.protocol.ToolSpec
import cox.provider.sidecar.SidecarWire
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

private const val ARCHIVED_MAX_TOKENS = 16384
private const val TOO_MANY_REQUESTS = 429
private const val UNAUTHORIZED = 401
private const val PLAIN_TEXT =
    "anthropic-snapshots/cox_provider_anthropic__request__tests__anthropic_request_plain_text.snap"

private val SCHEMA =
    buildJsonObject {
        put("type", "object")
        putJsonObject("properties") { putJsonObject("path") { put("type", "string") } }
    }

private val READ =
    ToolSpec("read", "Read a file", SCHEMA, deferred = false, risk = Risk.READ_ONLY, concurrency = Concurrency.PARALLEL)

// The request the archive's Anthropic body snapshots were taken from.
private fun archived(model: String): Request =
    request(model) {
        copy(
            system =
                listOf(
                    SystemBlock("<tool specs>", cache = true),
                    SystemBlock("You are cox.", cache = true),
                    SystemBlock("date: 2026-09-02", cache = false),
                ),
            tools = listOf(READ),
            maxTokens = ARCHIVED_MAX_TOKENS,
            thinking = Thinking.ADAPTIVE,
            cacheBreakpoints = listOf(1),
        )
    }

class RequestTest {
    @Test
    fun theAnthropicBodyIsTheArchivedOneAsATree() =
        runTest {
            val request =
                archived(
                    "claude-sonnet-5",
                ).copy(messages = listOf(Message(Role.USER, listOf(Content.Text("what does cox-provider own?")))))
            val recorded =
                record(SidecarWire.ANTHROPIC, request, fixture("anthropic/text_only.sse")) {
                    ProviderSection(baseUrl = it, fallbacks = true, cacheTtl = "5m")
                }
            assertEquals(Json.parseToJsonElement(fixture(PLAIN_TEXT).substringAfter("\n---\n")), recorded.body)
            assertEquals("/v1/messages", recorded.path)
            assertEquals("sk-test", recorded.headers["x-api-key"])
            assertEquals("server-side-fallback-2026-07-01", recorded.headers["anthropic-beta"])
        }

    @Test
    fun aToolRoundTripReachesAnthropicAsToolUseAndResult() =
        runTest {
            val id = CallId("01ARZ3NDEKTSV4RRFFQ69G5FA1")
            val messages =
                listOf(
                    Message(
                        Role.ASSISTANT,
                        listOf(Content.ToolUse(id, "read", buildJsonObject { put("path", "a.rs") })),
                    ),
                    Message(Role.USER, listOf(Content.ToolResult(id, "fn main() {}", isError = false))),
                )
            val body =
                record(
                    SidecarWire.ANTHROPIC,
                    request("claude-sonnet-5") {
                        copy(messages = messages)
                    },
                    fixture("anthropic/text_only.sse"),
                ).body
            val use =
                body["messages"]!!
                    .jsonArray[0]
                    .jsonObject["content"]!!
                    .jsonArray[0]
                    .jsonObject
            val result =
                body["messages"]!!
                    .jsonArray[1]
                    .jsonObject["content"]!!
                    .jsonArray[0]
                    .jsonObject
            assertEquals(JsonPrimitive(id.value), use["id"])
            assertEquals(buildJsonObject { put("path", "a.rs") }, use["input"])
            assertEquals(JsonPrimitive(id.value), result["tool_use_id"])
        }

    @Test
    fun chatSendsCoxsSchemasStopsAndUsage() =
        runTest {
            val request = request("gpt-5") { copy(tools = listOf(READ), stopSequences = listOf("END")) }
            val recorded = record(SidecarWire.CHAT, request, complete(fixture("openai-chat/text_only.sse")))
            val function =
                recorded.body["tools"]!!
                    .jsonArray[0]
                    .jsonObject["function"]!!
                    .jsonObject
            assertEquals(SCHEMA, function["parameters"])
            assertEquals(Json.parseToJsonElement("""["END"]"""), recorded.body["stop"])
            assertEquals(Json.parseToJsonElement("""{"include_usage":true}"""), recorded.body["stream_options"])
            assertEquals("/v1/chat/completions", recorded.path)
            assertEquals("Bearer sk-test", recorded.headers["authorization"])
        }

    @Test
    fun responsesSendsCoxsSchemasAndEffort() =
        runTest {
            val recorded =
                record(
                    SidecarWire.RESPONSES,
                    request("gpt-5") {
                        copy(tools = listOf(READ))
                    },
                    complete(fixture("openai-responses/text_only.sse")),
                )
            assertEquals(SCHEMA, recorded.body["tools"]!!.jsonArray[0].jsonObject["parameters"])
            assertEquals(Json.parseToJsonElement("""{"effort":"high"}"""), recorded.body["reasoning"])
            assertEquals("/v1/responses", recorded.path)
        }

    @Test
    fun aFailedStatusMapsAsTheNativeWiresMapIt() =
        runTest {
            val limited = """{"type":"error","error":{"type":"rate_limit_error","message":"slow down"}}"""
            val failure =
                assertFailsWith<ProviderException> {
                    record(
                        SidecarWire.ANTHROPIC,
                        request("m"),
                        limited,
                        status = TOO_MANY_REQUESTS,
                    )
                }
            assertEquals(ProviderError.RateLimited(retryAfter = null), failure.error)
            val denied =
                assertFailsWith<ProviderException> {
                    record(
                        SidecarWire.CHAT,
                        request("m"),
                        "{}",
                        status = UNAUTHORIZED,
                    )
                }
            assertEquals(ProviderError.Auth, denied.error)
        }

    @Test
    fun anErrorFrameIsTheFailure() =
        runTest {
            val start = fixture("anthropic/text_only.sse").substringBefore("event: content_block_start")
            val stream =
                start + "event: error\ndata: " + """{"type":"error","error":{"type":"overloaded_error"}}""" + "\n\n"
            val failure = assertFailsWith<ProviderException> { record(SidecarWire.ANTHROPIC, request("m"), stream) }
            assertEquals(ProviderError.Overloaded, failure.error)
        }

    @Test
    fun aStreamCutShortIsANetworkFailure() =
        runTest {
            val cut = fixture("anthropic/text_only.sse").substringBefore("event: message_delta")
            val failure = assertFailsWith<ProviderException> { record(SidecarWire.ANTHROPIC, request("m"), cut) }
            assertEquals(ProviderError.Network, failure.error)
        }
}
