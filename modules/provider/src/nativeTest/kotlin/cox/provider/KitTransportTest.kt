package cox.provider

import cox.protocol.ProviderError
import cox.protocol.ProviderException
import http.HttpBody
import http.HttpClient
import http.HttpException
import http.HttpHead
import http.HttpRequest
import http.HttpResponse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import loopback.LoopbackServer
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** What the kit hands a stream handler; the scripted client below plays the engine. */
private typealias Handler = suspend (HttpHead, HttpBody) -> Any?

private class ScriptedClient(
    private val answer: suspend (Handler) -> Any?,
) : HttpClient {
    val methods = mutableListOf<String>()

    override suspend fun post(req: HttpRequest): HttpResponse = error("KitTransport streams every call")

    override suspend fun <T> stream(
        req: HttpRequest,
        handle: suspend (HttpHead, HttpBody) -> T,
    ): T = answered("GET", handle)

    override suspend fun <T> streamPost(
        req: HttpRequest,
        handle: suspend (HttpHead, HttpBody) -> T,
    ): T = answered("POST", handle)

    @Suppress("UNCHECKED_CAST")
    private suspend fun <T> answered(
        method: String,
        handle: suspend (HttpHead, HttpBody) -> T,
    ): T {
        methods += method
        return answer(handle as Handler) as T
    }

    override fun close() = Unit
}

/** The transport against a scripted kit client: silence limits, failure mapping and cancellation. */
class KitTransportTest {
    private val ok = HttpHead(200, emptyList())

    private fun call(
        url: String,
        body: String? = null,
        headers: List<Header> = emptyList(),
    ) = HttpCall(url, headers, body, timeoutS = TIMEOUT_S)

    @Test
    fun noHeadWithinTheSilenceLimitIsATimeout() =
        runTest {
            val client = ScriptedClient { awaitCancellation() }
            val error =
                assertFailsWith<ProviderException> {
                    KitTransport(
                        client,
                    ).exchange(call("http://x/", "{}")) { it.status }
                }
            assertEquals(ProviderError.Timeout, error.error)
            assertEquals(listOf("POST"), client.methods)
        }

    @Test
    fun aBodyThatGoesSilentIsATimeoutWhileASlowButSteadyOneIsNot() =
        runTest {
            var reads = 0
            val steady =
                ScriptedClient { handle ->
                    handle(
                        ok,
                        HttpBody { buffer ->
                            kotlinx.coroutines.delay(STEADY_GAP_MS)
                            if (reads++ < STEADY_READS) {
                                buffer[0] = 'x'.code.toByte()
                                1
                            } else {
                                -1
                            }
                        },
                    )
                }
            // The call outlasts its silence limit several times over and still succeeds.
            assertEquals("x".repeat(STEADY_READS), KitTransport(steady).exchange(call("http://x/")) { it.text() })

            val stalled = ScriptedClient { handle -> handle(ok, HttpBody { awaitCancellation() }) }
            val error =
                assertFailsWith<ProviderException> { KitTransport(stalled).exchange(call("http://x/")) { it.text() } }
            assertEquals(ProviderError.Timeout, error.error)
        }

    @Test
    fun everyEngineFailureMapsToNetworkOrTimeout() =
        runTest {
            val expected =
                mapOf(
                    HttpException.Kind.Connect to ProviderError.Network,
                    HttpException.Kind.ConnectTimeout to ProviderError.Network,
                    HttpException.Kind.Io to ProviderError.Network,
                    HttpException.Kind.RequestTimeout to ProviderError.Timeout,
                    HttpException.Kind.SocketTimeout to ProviderError.Timeout,
                )
            assertEquals(HttpException.Kind.entries.toSet(), expected.keys)
            for ((kind, error) in expected) {
                val noResponse = ScriptedClient { throw HttpException(kind, "no response") }
                val first =
                    assertFailsWith<ProviderException> {
                        KitTransport(
                            noResponse,
                        ).exchange(call("http://x/")) { it.status }
                    }
                assertEquals(error, first.error, "$kind before the head")
                val midBody = ScriptedClient { handle -> handle(ok, HttpBody { throw HttpException(kind, "broken") }) }
                val second =
                    assertFailsWith<ProviderException> {
                        KitTransport(
                            midBody,
                        ).exchange(call("http://x/")) { it.text() }
                    }
                assertEquals(error, second.error, "$kind in the body")
            }
        }

    /** Ktor cancels a body the reader left unread and may report that as I/O after the reply was read (linuxX64 CI). */
    @Test
    fun aFailureWhileTheEngineLetsGoOfAReadReplyIsNotTheCalls() =
        runTest {
            val client =
                ScriptedClient { handle ->
                    val read = handle(ok, HttpBody { -1 })
                    throw HttpException(HttpException.Kind.Io, "closed after reading $read, cancelling the unread body")
                }
            assertEquals(ok.status, KitTransport(client).exchange(call("http://x/")) { it.status })
        }

    /**
     * Ktor cancels a body left unread, and its Curl engine can hand that cancellation to the next call, which then
     * fails with a network error that is not its own (linuxX64 CI).
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aShortReplyIsReadToItsEndEvenWhenOnlyItsStatusIsWanted() =
        runTest {
            suspend fun bytesLeft(vararg headers: Pair<String, String>): Int {
                var left = SHORT_REPLY
                val client =
                    ScriptedClient { handle ->
                        handle(
                            HttpHead(404, headers.toList()),
                            HttpBody { if (left == 0) -1 else 1.also { left -= 1 } },
                        )
                    }
                assertEquals(404, KitTransport(client).exchange(call("http://x/")) { it.status })
                return left
            }
            assertEquals(0, bytesLeft("Content-Length" to "$SHORT_REPLY"))
            // A stream declares no length and may never end; a long download is not worth finishing.
            assertEquals(SHORT_REPLY, bytesLeft())
            assertEquals(SHORT_REPLY, bytesLeft("Content-Length" to "1000000"))
            assertEquals(0, currentTime)

            // A server that goes silent in the middle of a short reply holds the call for the drain limit only.
            val head = HttpHead(200, listOf("Content-Length" to "$SHORT_REPLY"))
            val stalled = ScriptedClient { handle -> handle(head, HttpBody { awaitCancellation() }) }
            assertEquals(200, KitTransport(stalled).exchange(call("http://x/")) { it.status })
            assertEquals(DRAIN_LIMIT_MS, currentTime)
        }

    @Test
    fun cancellingTheCallerStopsTheRead() =
        runTest {
            val reading = CompletableDeferred<Unit>()
            val stopped = CompletableDeferred<Unit>()
            val client =
                ScriptedClient { handle ->
                    handle(
                        ok,
                        HttpBody {
                            reading.complete(Unit)
                            try {
                                awaitCancellation()
                            } finally {
                                stopped.complete(Unit)
                            }
                        },
                    )
                }
            val job =
                launch {
                    KitTransport(
                        client,
                    ).exchange(HttpCall("http://x/", timeoutS = LONG_TIMEOUT_S)) { it.body.collect() }
                }
            reading.await()
            job.cancelAndJoin()
            assertTrue(stopped.isCompleted)
        }

    @Test
    fun theReaderRunsInTheCallersCoroutineWhateverThreadTheEngineUses() =
        // Real time: the engine's dispatcher is a real one, which virtual time would race.
        runBlocking {
            // Ktor hands the response to its handler on its own dispatcher; a wire emits its events from `read`.
            val client = ScriptedClient { handle -> withContext(Dispatchers.Default) { handle(ok, HttpBody { -1 }) } }
            val events = flow { KitTransport(client).exchange(call("http://x/")) { emit(it.status) } }.toList()
            assertEquals(listOf(200), events)
        }

    @Test
    fun headerNamesAreLowerCasedAndTheFirstValueWins() =
        runTest {
            val head = HttpHead(200, listOf("Set-Cookie" to "a", "set-cookie" to "b", "X-Thing" to "1"))
            val client = ScriptedClient { handle -> handle(head, HttpBody { -1 }) }
            val headers = KitTransport(client).exchange(call("http://x/")) { it.headers }
            assertEquals(mapOf("set-cookie" to "a", "x-thing" to "1"), headers)
        }

    /** The Curl engine ends a body the server cut short with a plain end of stream, not an error. */
    @Test
    fun aBodyShorterThanItsDeclaredLengthIsANetworkError() =
        runTest {
            fun engine(vararg headers: Pair<String, String>): ScriptedClient {
                var sent = false
                return ScriptedClient { handle ->
                    handle(
                        HttpHead(200, headers.toList()),
                        HttpBody { buffer ->
                            if (sent) {
                                -1
                            } else {
                                sent = true
                                "ping".encodeToByteArray().copyInto(buffer)
                                "ping".length
                            }
                        },
                    )
                }
            }
            val cut = engine("Content-Length" to "1000")
            val error =
                assertFailsWith<ProviderException> { KitTransport(cut).exchange(call("http://x/")) { it.text() } }
            assertEquals(ProviderError.Network, error.error)

            assertEquals(
                "ping",
                KitTransport(engine("Content-Length" to "4")).exchange(call("http://x/")) { it.text() },
            )
            assertEquals("ping", KitTransport(engine()).exchange(call("http://x/")) { it.text() })
            // An engine that inflates a compressed body hands over a different count than the header declares.
            val inflated = engine("Content-Length" to "1000", "Content-Encoding" to "gzip")
            assertEquals("ping", KitTransport(inflated).exchange(call("http://x/")) { it.text() })
        }

    private companion object {
        const val TIMEOUT_S = 5
        const val LONG_TIMEOUT_S = 3_600
        const val STEADY_READS = 12
        const val STEADY_GAP_MS = 4_000L
        const val SHORT_REPLY = 4
        const val DRAIN_LIMIT_MS = 1_000L
    }
}
