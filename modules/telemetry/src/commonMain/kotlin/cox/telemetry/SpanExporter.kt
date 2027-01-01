package cox.telemetry

import cox.provider.Header
import cox.provider.HttpCall
import cox.provider.HttpTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** How much the exporter holds and how long it tries. */
internal data class ExportLimits(
    /** Finished spans waiting to be sent; the next one is dropped. */
    val queue: Int = QUEUED_SPANS,
    /** Spans in one request. */
    val batch: Int = BATCH_SPANS,
    /** How long the first span of a request waits for more. */
    val gather: Duration = GATHER_S.seconds,
    /** The most one request may take. */
    val send: Duration = SEND_S.seconds,
    /** Requests made for one batch before it is given up. */
    val attempts: Int = ATTEMPTS,
    /** The wait before the second attempt; each further one waits twice as long. */
    val backoff: Duration = 1.seconds,
    /** The most closing a session waits for what is still queued. */
    val flush: Duration = FLUSH_S.seconds,
)

private const val QUEUED_SPANS = 2048
private const val BATCH_SPANS = 256
private const val GATHER_S = 5
private const val SEND_S = 10
private const val ATTEMPTS = 3
private const val FLUSH_S = 2

/**
 * Sends finished spans from a coroutine of its own. [offer] only puts a span into a bounded queue and never waits: a
 * full queue drops the span. A collector that is slow, gone or refuses costs spans and nothing else, and [close] waits
 * for it no longer than [ExportLimits.flush].
 */
internal class SpanExporter(
    private val target: OtlpTarget,
    private val http: HttpTransport,
    context: CoroutineContext,
    private val limits: ExportLimits = ExportLimits(),
) {
    private val queue = Channel<Span>(limits.queue)
    private val scope = CoroutineScope(context + SupervisorJob())
    private val closing = CompletableDeferred<Unit>()
    private val pump = scope.launch(start = CoroutineStart.LAZY) { pump() }

    /** Spans the collector took. */
    var sent: Int = 0
        private set

    /** Spans given up after a request failed. */
    var lost: Int = 0
        private set

    /** Spans the full queue had no room for. */
    var dropped: Int = 0
        private set

    fun start() {
        pump.start()
    }

    fun offer(span: Span) {
        if (queue.trySend(span).isFailure) dropped += 1
    }

    /** Sends what is queued, within the limit, and stops. */
    suspend fun close() {
        queue.close()
        closing.complete(Unit)
        withTimeoutOrNull(limits.flush) { pump.join() }
        scope.cancel()
    }

    private suspend fun pump() {
        while (true) {
            val first = queue.receiveCatching().getOrNull() ?: return
            pause(limits.gather)
            val batch = arrayListOf(first)
            while (batch.size < limits.batch) batch += queue.tryReceive().getOrNull() ?: break
            if (deliver(batch)) sent += batch.size else lost += batch.size
        }
    }

    private suspend fun deliver(batch: List<Span>): Boolean {
        val body = OtlpJson.traces(target.resource, batch)
        var status = send(body)
        var wait = limits.backoff
        var attempts = 1
        // A session that is ending gets no further wait: whoever waits for it should not wait for a backoff.
        while (attempts < limits.attempts && worthRetrying(status) && !closing.isCompleted) {
            pause(wait)
            wait += wait
            attempts += 1
            status = send(body)
        }
        return status in SUCCESS
    }

    // The status of the answer; `null` when there was none in time. Nothing an engine throws may reach the scope: an
    // uncaught failure in a coroutine ends a native process.
    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private suspend fun send(body: String): Int? =
        try {
            val call = HttpCall(target.url, HEADERS + target.headers, body, limits.send.inWholeSeconds.toInt())
            withTimeoutOrNull(limits.send) { http.exchange(call) { it.status } }
        } catch (_: Exception) {
            // Only the exporter's own end is passed on; a timeout inside the engine is one more failed request.
            currentCoroutineContext().ensureActive()
            null
        }

    private fun worthRetrying(status: Int?): Boolean = status == null || status in WORTH_RETRYING

    /** Waits for [time], or less when the session ends. */
    private suspend fun pause(time: Duration) {
        withTimeoutOrNull(time) { closing.await() }
    }

    private companion object {
        val HEADERS = listOf(Header("content-type", "application/json"))

        const val FIRST_SUCCESS = 200
        const val LAST_SUCCESS = 299
        val SUCCESS = FIRST_SUCCESS..LAST_SUCCESS

        // The statuses OTLP/HTTP names as worth another try.
        const val TOO_MANY_REQUESTS = 429
        const val BAD_GATEWAY = 502
        const val UNAVAILABLE = 503
        const val GATEWAY_TIMEOUT = 504
        val WORTH_RETRYING = setOf(TOO_MANY_REQUESTS, BAD_GATEWAY, UNAVAILABLE, GATEWAY_TIMEOUT)
    }
}
