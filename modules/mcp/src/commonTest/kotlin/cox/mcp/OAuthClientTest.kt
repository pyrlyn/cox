package cox.mcp

import cox.jsonrpc.obj
import cox.jsonrpc.text
import cox.protocol.McpServerConfig
import cox.provider.HttpCall
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

private const val BASE = "https://mcp.test"
private const val TOKEN = "tok-1"

private val JSON_REPLY = mapOf("content-type" to "application/json")

/** The MCP side: answers `initialize` and `tools/list` for whatever id the client picked; notifications get a 202. */
private fun rpc(body: String): Answer {
    val message = json(body)
    val result =
        when (message.text("method")) {
            "initialize" -> {
                json(
                    """{"protocolVersion":${message.obj("params")?.get("protocolVersion")},
                    "capabilities":{"tools":{}},"serverInfo":{"name":"t","version":"0"}}""",
                )
            }

            "tools/list" -> {
                toolsList("""{"name":"echo","inputSchema":{"type":"object"}}""")
            }

            else -> {
                return Answer(202)
            }
        }
    val reply =
        buildJsonObject {
            put("jsonrpc", JsonPrimitive("2.0"))
            put("id", message.getValue("id"))
            put("result", result)
        }
    return Answer(200, reply.toString(), JSON_REPLY)
}

/** The token endpoint: a code is good, a refresh is rejected for good. */
private fun token(call: HttpCall): Answer =
    if ("grant_type=refresh_token" in call.body.orEmpty()) {
        Answer(400, """{"error":"invalid_grant"}""", JSON_REPLY)
    } else {
        Answer(
            200,
            """{"access_token":"$TOKEN","token_type":"bearer","expires_in":3600,"refresh_token":"r-1"}""",
            JSON_REPLY,
        )
    }

/**
 * One scripted host plays both the authorization server and the MCP server: no bearer gets a 401 with the RFC 9728
 * pointer; then the metadata, registration and token endpoints; the right bearer gets the JSON-RPC answers.
 */
private fun oauthServer(): RoutedHttp =
    RoutedHttp { call ->
        val mcp = call.url == "$BASE/mcp" && call.method == HttpCall.POST
        when {
            mcp && call.header("authorization") == "Bearer $TOKEN" -> {
                rpc(call.body.orEmpty())
            }

            mcp -> {
                Answer(
                    401,
                    headers =
                        mapOf(
                            "www-authenticate" to
                                "Bearer resource_metadata=\"$BASE/.well-known/oauth-protected-resource\"",
                        ),
                )
            }

            call.url == "$BASE/.well-known/oauth-protected-resource" -> {
                Answer(200, """{"resource":"$BASE/mcp","authorization_servers":["$BASE"]}""", JSON_REPLY)
            }

            call.url == "$BASE/.well-known/oauth-authorization-server" -> {
                Answer(
                    200,
                    """{"issuer":"$BASE","authorization_endpoint":"$BASE/authorize","token_endpoint":"$BASE/token",
                    "registration_endpoint":"$BASE/register","response_types_supported":["code"],
                    "code_challenge_methods_supported":["S256"]}""",
                    JSON_REPLY,
                )
            }

            call.url == "$BASE/register" -> {
                Answer(201, """{"client_id":"cid","redirect_uris":[]}""", JSON_REPLY)
            }

            call.url == "$BASE/token" -> {
                token(call)
            }

            else -> {
                Answer(404)
            }
        }
    }

private val SERVERS = mapOf("srv" to McpServerConfig(url = "$BASE/mcp"))

/** Ported from the archive's `client.rs` unit tests, with a scripted HTTP world instead of wiremock. */
class OAuthClientTest {
    @Test
    fun oauth401ThenTokenThen200() =
        real {
            val http = oauthServer()
            val redirects = FakeRedirects()
            val secrets = MemorySecrets()
            // The test is the browser: it reads `state` and `redirect_uri` off the URL and calls back with a code.
            val auth = Auth(secrets, prompt = Prompt { redirects.browse(it) })
            val got = connectAll(SERVERS, ConnectOptions(5.seconds, deferred = true), auth, platform(http, redirects))
            assertEquals(emptyList(), got.notices)
            assertEquals(1, got.clients.size)
            assertEquals(listOf("mcp__srv__echo"), got.tools.map { it.spec.name })
            val stored = assertNotNull(secrets.store("srv").load())
            assertEquals(JsonPrimitive(TOKEN), stored.tokenResponse?.get("access_token"))
            got.clients.forEach { it.close() }
        }

    @Test
    fun oauthRefreshFailureIsAWarning() =
        real {
            val secrets = MemorySecrets()
            val dead = json("""{"access_token":"old","token_type":"bearer","expires_in":1,"refresh_token":"dead"}""")
            secrets.store("srv").save(StoredCredentials("cid", dead, tokenReceivedAt = NOW - 100))
            // No prompt means no login allowance: the handshake timeout is the whole budget, and a loaded machine
            // stalled past 5 s turned this into a "no handshake" notice (T22.8). The timeout is not the claim.
            val got =
                connectAll(SERVERS, ConnectOptions(60.seconds, deferred = true), Auth(secrets), platform(oauthServer()))
            assertTrue(got.clients.isEmpty() && got.tools.isEmpty())
            assertEquals(listOf("mcp server `srv` skipped: token expired, run `cox mcp login srv`"), got.notices)
        }
}
