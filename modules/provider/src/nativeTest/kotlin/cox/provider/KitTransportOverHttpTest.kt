package cox.provider

import cox.protocol.ProviderError
import cox.protocol.ProviderException
import kotlinx.coroutines.runBlocking
import loopback.LoopbackServer
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The transport over the platform engine, against a local server that answers exactly what each test needs. */
@OptIn(ExperimentalAtomicApi::class)
class KitTransportOverHttpTest {
    private fun call(
        url: String,
        body: String? = null,
        headers: List<Header> = emptyList(),
    ) = HttpCall(url, headers, body, timeoutS = TIMEOUT_S)

    private fun response(
        status: String,
        body: String,
        vararg headers: String,
    ): ByteArray =
        (
            "HTTP/1.1 $status\r\n" + headers.joinToString("") { "$it\r\n" } +
                "Content-Length: ${body.encodeToByteArray().size}\r\nConnection: close\r\n\r\n$body"
        ).encodeToByteArray()

    @Test
    fun aPostSendsItsHeadersAndBodyAndStreamsTheReply() =
        runBlocking {
            val seen = AtomicReference("")
            val sse = "event: ping\ndata: {}\n\n".repeat(LONG_STREAM)
            LoopbackServer { request ->
                seen.store(request.decodeToString())
                response("200 OK", sse, "Content-Type: text/event-stream", "X-Request-Id: r-1")
            }.use { server ->
                KitTransport.platform().use { transport ->
                    val headers =
                        listOf(
                            Header("content-type", "application/json"),
                            Header("x-api-key", "k-test", sensitive = true),
                        )
                    transport.exchange(call("${server.url}/v1/messages", """{"model":"m"}""", headers)) { reply ->
                        assertEquals(200, reply.status)
                        assertEquals("text/event-stream", reply.headers["content-type"])
                        assertEquals("r-1", reply.headers["x-request-id"])
                        assertEquals(sse, reply.text())
                    }
                }
            }
            val request = seen.load()
            assertTrue(request.startsWith("POST /v1/messages HTTP/1.1\r\n"), request)
            assertTrue(request.lines().any { it.equals("x-api-key: k-test", ignoreCase = true) }, request)
            assertTrue(request.endsWith("\r\n\r\n{\"model\":\"m\"}"), request)
        }

    @Test
    fun aCallWithoutABodyIsAGet() =
        runBlocking {
            val seen = AtomicReference("")
            LoopbackServer { request ->
                seen.store(request.decodeToString())
                response("200 OK", "{}")
            }.use { server ->
                KitTransport.platform().use { transport ->
                    assertEquals("{}", transport.exchange(call("${server.url}/api/v0/models")) { it.text() })
                }
            }
            assertTrue(seen.load().startsWith("GET /api/v0/models HTTP/1.1\r\n"), seen.load())
        }

    @Test
    fun aFailedStatusIsAReplyThatMapsToItsFailure() =
        runBlocking {
            LoopbackServer {
                response(
                    "429 Too Many Requests",
                    """{"error":{"message":"slow down"}}""",
                    "Retry-After: 7",
                )
            }.use { server ->
                KitTransport.platform().use { transport ->
                    val failure =
                        transport.exchange(call("${server.url}/v1/messages", "{}")) { reply ->
                            assertEquals(false, reply.ok)
                            reply.failure()
                        }
                    assertEquals(ProviderError.RateLimited(retryAfter = RETRY_AFTER_S), failure)
                }
            }
        }

    @Test
    fun aServerThatIsNotThereIsANetworkError() =
        runBlocking {
            // A port that was just free: nothing listens on it once the server is closed.
            val url = LoopbackServer { ByteArray(0) }.use { it.url }
            KitTransport.platform().use { transport ->
                val error =
                    assertFailsWith<ProviderException> {
                        transport.exchange(
                            call("$url/v1/messages", "{}"),
                        ) { it.text() }
                    }
                assertEquals(ProviderError.Network, error.error)
            }
        }

    @Test
    fun aBodyCutShortIsANetworkError() =
        runBlocking {
            LoopbackServer {
                "HTTP/1.1 200 OK\r\nContent-Length: 1000\r\nConnection: close\r\n\r\nevent: ping\n".encodeToByteArray()
            }.use { server ->
                KitTransport.platform().use { transport ->
                    val error =
                        assertFailsWith<ProviderException> {
                            transport.exchange(
                                call(server.url, "{}"),
                            ) { it.text() }
                        }
                    assertEquals(ProviderError.Network, error.error)
                }
            }
        }

    // `cox_http` checks a plugin's URL against its allow-list once: a redirect followed under it would reach a host
    // nobody checked.
    @Test
    fun theTransportWithoutRedirectsHandsBackTheRedirectItself() =
        runBlocking {
            val requests = AtomicInt(0)
            LoopbackServer {
                if (requests.fetchAndAdd(1) == 0) {
                    response("302 Found", "", "Location: /elsewhere")
                } else {
                    response("200 OK", "followed")
                }
            }.use { server ->
                KitTransport.withoutRedirects().use { transport ->
                    val reply = transport.exchange(call("${server.url}/start")) { it.status to it.headers["location"] }
                    assertEquals(302 to "/elsewhere", reply)
                }
            }
            assertEquals(1, requests.load())
        }

    private companion object {
        const val TIMEOUT_S = 5
        const val RETRY_AFTER_S = 7L

        /** Enough events that the body cannot arrive in one read. */
        const val LONG_STREAM = 4_000
    }
}
