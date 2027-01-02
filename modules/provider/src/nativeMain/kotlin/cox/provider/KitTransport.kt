package cox.provider

import cox.protocol.ProviderError
import cox.protocol.ProviderException
import http.HttpBody
import http.HttpClient
import http.HttpClientFactory
import http.HttpException
import http.HttpHead
import http.HttpRequest
import http.HttpSettings
import http.ktor.KtorHttp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The [HttpTransport] over the pyrlyn kit client, whose engine is the platform's own (Darwin, Curl, WinHttp).
 *
 * The silence limit of a call is enforced here, not by the engine: an engine's socket timeout is fixed per client
 * and not every engine has one, while [HttpCall.timeoutS] changes per section. The wait for the head and each read
 * of the body may each last that long; the call as a whole has no limit, so a long answer streams for minutes.
 *
 * The engine hands the response over on a dispatcher of its own, where a wire could not emit to the flow its
 * caller collects. So the exchange runs in a child coroutine that passes the head and the open body back, and
 * `read` runs in the caller's coroutine while the child holds the connection open.
 *
 * A short reply whose body the caller left unread is read to its end before the connection goes. Ktor would cancel
 * that body, and its Curl engine keys a late cancellation by the address of the transfer: the next call can get the
 * same address, and then fails with the error of the call before it.
 */
public class KitTransport(
    private val client: HttpClient,
) : HttpTransport,
    AutoCloseable {
    override suspend fun <T> exchange(
        call: HttpCall,
        read: suspend (HttpReply) -> T,
    ): T {
        val silence = call.timeoutS.coerceAtLeast(1).seconds
        val request =
            HttpRequest(
                call.url,
                call.headers.map { it.name to it.value },
                call.body?.encodeToByteArray() ?: NO_BODY,
            )
        return try {
            coroutineScope {
                val opened = CompletableDeferred<HttpReply>()
                val finished = CompletableDeferred<Unit>()
                // An engine failure fails this child, and with it the scope, which rethrows it below.
                launch {
                    val hold: suspend (HttpHead, HttpBody) -> Unit = { head, body ->
                        val reply = reply(head, body, silence)
                        opened.complete(reply)
                        // When `read` failed, the scope cancels this child here, and the drain with it.
                        finished.await()
                        if (isShort(reply)) drain(body)
                    }
                    try {
                        if (call.body == null) client.stream(request, hold) else client.streamPost(request, hold)
                    } catch (e: HttpException) {
                        // Ktor cancels a body the reader left unread as it lets the connection go, and may
                        // report that as I/O after the reply was read; only a failure before then is the call's.
                        if (!finished.isCompleted) throw e
                    }
                }
                val reply =
                    withTimeoutOrNull(silence) { opened.await() } ?: throw ProviderException(ProviderError.Timeout)
                try {
                    read(reply)
                } finally {
                    finished.complete(Unit)
                }
            }
        } catch (e: HttpException) {
            throw ProviderException(mapped(e), e)
        }
    }

    override fun close(): Unit = client.close()

    public companion object {
        /** No engine timeout cuts a call short: [exchange] keeps its own silence limit. */
        private const val UNLIMITED_MS = Long.MAX_VALUE

        /** How long a TCP and TLS handshake may take before the call is [ProviderError.Network]. */
        private const val CONNECT_TIMEOUT_MS = 10_000L

        /** The most one body read hands over. */
        private const val CHUNK = 16 * 1024

        /** A reply that declares no more than this is read to its end even when the caller wants only its status. */
        private const val SHORT_BODY = 64 * 1024L

        /** How long the rest of a short reply may take; past it the connection is dropped as it is. */
        private val DRAIN_LIMIT = 1.seconds

        private val NO_BODY = ByteArray(0)

        /** The settings every call shares; see the class comment for why read timeouts are not among them. */
        public val SETTINGS: HttpSettings = HttpSettings(CONNECT_TIMEOUT_MS, UNLIMITED_MS, UNLIMITED_MS)

        /** The transport over the platform engine. */
        public fun platform(factory: HttpClientFactory = KtorHttp.FACTORY): KitTransport =
            KitTransport(factory.create(SETTINGS))

        /**
         * The transport that hands a redirect back as the reply: `cox_http` checks a plugin's URL once, and a plugin
         * download refuses a hop away from https (`redirectTarget`), so neither may be followed unseen.
         */
        public fun withoutRedirects(): KitTransport = KitTransport(NoRedirectHttp(SETTINGS))

        /** A connection that could not be made or broke is [ProviderError.Network]; a stalled one is a timeout. */
        internal fun mapped(e: HttpException): ProviderError =
            when (e.kind) {
                HttpException.Kind.RequestTimeout, HttpException.Kind.SocketTimeout -> ProviderError.Timeout

                HttpException.Kind.ConnectTimeout,
                HttpException.Kind.Connect,
                HttpException.Kind.Io,
                -> ProviderError.Network
            }

        private fun reply(
            head: HttpHead,
            body: HttpBody,
            silence: Duration,
        ): HttpReply {
            val headers = LinkedHashMap<String, String>()
            // The first value wins, as a lookup by name on the head itself would answer.
            for ((name, value) in head.headers) {
                val key = name.lowercase()
                if (key !in headers) headers[key] = value
            }
            return HttpReply(head.status, headers, chunks(body, silence, declaredLength(headers)))
        }

        /**
         * The byte count the server promised, when the engine hands the body over as it came. An engine that
         * inflates a compressed body delivers another count, so an encoded body has no length to check.
         */
        private fun declaredLength(headers: Map<String, String>): Long? =
            headers["content-length"]
                ?.toLongOrNull()
                ?.takeIf { headers["content-encoding"].let { it == null || it.equals("identity", ignoreCase = true) } }

        /** A stream declares no length, so an answer the caller stopped reading never holds the call open. */
        private fun isShort(reply: HttpReply): Boolean {
            val declared = declaredLength(reply.headers)
            return declared != null && declared <= SHORT_BODY
        }

        private suspend fun drain(body: HttpBody) {
            val buffer = ByteArray(CHUNK)
            withTimeoutOrNull(DRAIN_LIMIT) {
                do {
                    val count = body.read(buffer)
                } while (count >= 0)
            }
        }

        private fun chunks(
            body: HttpBody,
            silence: Duration,
            declared: Long?,
        ): Flow<ByteArray> =
            flow {
                val buffer = ByteArray(CHUNK)
                var received = 0L
                while (true) {
                    val count =
                        withTimeoutOrNull(silence) { readMapped(body, buffer) }
                            ?: throw ProviderException(ProviderError.Timeout)
                    if (count < 0) break
                    received += count
                    if (count > 0) emit(buffer.copyOf(count))
                }
                // Darwin reports a connection closed mid-body as an error; Curl ends the body as if it were whole.
                if (declared != null && received < declared) throw ProviderException(ProviderError.Network)
            }

        private suspend fun readMapped(
            body: HttpBody,
            buffer: ByteArray,
        ): Int =
            try {
                body.read(buffer)
            } catch (e: HttpException) {
                throw ProviderException(mapped(e), e)
            }
    }
}
