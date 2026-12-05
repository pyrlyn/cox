package cox.cloudagents

import cox.protocol.ProviderError
import cox.protocol.ProviderException
import cox.provider.Credentials
import cox.provider.Header
import cox.provider.HttpCall
import cox.provider.HttpReply
import cox.provider.HttpTransport
import cox.provider.RetryPolicy
import cox.provider.SseFrame
import cox.provider.failure
import cox.provider.sseFrames
import cox.provider.text
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.serializer
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds

/** Why a Cloud Agents call failed. No case carries the key. */
public sealed interface CloudError {
    /** The text shown to the user. */
    public fun describe(): String

    public data class Http(
        val error: ProviderError,
    ) : CloudError {
        override fun describe(): String = "cursor cloud: ${error.describe()}"
    }

    public data class Decode(
        val detail: String,
    ) : CloudError {
        override fun describe(): String = "cursor cloud sent an unreadable response: $detail"
    }

    public data class InvalidId(
        val id: String,
    ) : CloudError {
        override fun describe(): String = "cursor cloud: refusing the id \"$id\""
    }

    /** Cursor no longer keeps this run's stream; [CloudClient.getRun] has the final state. */
    public data object StreamExpired : CloudError {
        override fun describe(): String = "cursor cloud: the run's stream expired"
    }
}

public class CloudException(
    public val error: CloudError,
    cause: Throwable? = null,
) : Exception(error.describe(), cause)

/**
 * Create, follow up, read, stream, cancel and read usage over the shared [HttpTransport]. Only GETs retry: a
 * repeated create could start and bill a second run. A dropped stream resumes with `Last-Event-ID` instead of
 * starting over. The host is fixed: no manifest, config or environment value moves the key to another server. The
 * key is held for redaction only; it reaches the wire as one sensitive `Authorization` header and never an error.
 */
public class CloudClient(
    http: HttpTransport,
    key: String,
    policy: RetryPolicy = RetryPolicy(),
    noise: () -> Double = Random::nextDouble,
) {
    // Throws ProviderException(Auth) for a key that cannot be a header value, before any request.
    private val wire = Exchange(http, key, policy, noise)

    override fun toString(): String = "CloudClient($API)"

    public suspend fun createAgent(request: CreateAgentRequest): CreateAgentResponse =
        post("/v1/agents", WireJson.encodeToString(request))

    public suspend fun createRun(
        agent: String,
        request: CreateRunRequest,
    ): CreateRunResponse = post("/v1/agents/${id(agent)}/runs", WireJson.encodeToString(request))

    public suspend fun getRun(
        agent: String,
        run: String,
    ): Run = get("/v1/agents/${id(agent)}/runs/${id(run)}")

    public suspend fun cancelRun(
        agent: String,
        run: String,
    ): CancelResponse = post("/v1/agents/${id(agent)}/runs/${id(run)}/cancel", EMPTY_BODY)

    public suspend fun usage(agent: String): UsageResponse = get("/v1/agents/${id(agent)}/usage")

    /**
     * The run's events, ending after `done`. A dropped connection re-reads the run and, unless it ended, resumes
     * after the last event seen and skips the `status` frame Cursor re-sends on every resume, so no event arrives
     * twice. A run that ended with its stream cut short ends the flow without its `result`: [getRun] has it.
     */
    public fun streamRun(
        agent: String,
        run: String,
    ): Flow<StreamEvent> {
        val path = "/v1/agents/${id(agent)}/runs/${id(run)}"
        return flow { Live(path, this).follow() }
    }

    // Sent exactly once: a retried create could start a second billed run.
    private suspend inline fun <reified T> post(
        path: String,
        body: String,
    ): T = wire.decode(serializer(), wire.text(wire.call(path, body)))

    private suspend inline fun <reified T> get(path: String): T =
        wire.retried { wire.decode(serializer<T>(), wire.text(wire.call(path))) }

    /** One stream being followed: the last event id seen, and the drops since an event last arrived. */
    private inner class Live(
        private val path: String,
        private val out: FlowCollector<StreamEvent>,
    ) {
        private var lastId: String? = null
        private var failures = 0
        private var resumed = false

        suspend fun follow() {
            var ended = false
            while (!ended) {
                ended =
                    when (val connection = connect()) {
                        Connection.Done, Connection.Expired -> true
                        is Connection.Refused -> throw connection.failure
                        is Connection.Retry -> backoff(connection.error)
                        Connection.Dropped -> terminal() || backoff(ProviderError.Network)
                    }
            }
        }

        // One connection: how it ended. Frames are emitted as they come, inside the open connection.
        private suspend fun connect(): Connection {
            var opened = false
            val headers =
                listOf(Header(ACCEPT, EVENT_STREAM)) + listOfNotNull(lastId?.let { Header(LAST_EVENT_ID, it) })
            return try {
                wire.http.exchange(wire.call("$path/stream", extra = headers)) { reply ->
                    when {
                        reply.status == Exchange.GONE -> {
                            Connection.Expired
                        }

                        !reply.ok -> {
                            opening(reply.failure())
                        }

                        else -> {
                            opened = true
                            // Stops reading at `done`: a server may hold the connection open after it.
                            var done = false
                            reply.body
                                .sseFrames()
                                .takeWhile { frame -> !deliver(frame).also { done = it } }
                                .collect()
                            if (done) Connection.Done else Connection.Dropped
                        }
                    }
                }
            } catch (failed: ProviderException) {
                if (opened) Connection.Dropped else opening(failed.error)
            }
        }

        private fun opening(error: ProviderError): Connection =
            if (RetryPolicy.retryable(error)) {
                Connection.Retry(error)
            } else {
                Connection.Refused(CloudException(CloudError.Http(wire.scrubbed(error))))
            }

        // Whether the stream is over: `done`, or a frame that does not fit its documented type.
        private suspend fun deliver(frame: SseFrame): Boolean {
            frame.id?.let { lastId = it }
            val name = frame.event ?: MESSAGE
            val skip = resumed && name == STATUS
            resumed = false
            if (skip) return false
            failures = 0
            val event =
                try {
                    StreamEvent.parse(name, frame.data)
                } catch (bad: SerializationException) {
                    throw CloudException(CloudError.Decode(wire.scrub(bad.message.orEmpty())), bad)
                }
            out.emit(event)
            return event == StreamEvent.Done
        }

        private suspend fun terminal(): Boolean = get<Run>(path).status.isTerminal

        // Waits before the next reopen and answers false, the follow not ended; throws once the retries are spent.
        private suspend fun backoff(error: ProviderError): Boolean {
            if (failures >= wire.policy.maxRetries) throw CloudException(CloudError.Http(error))
            val wait = minOf(wire.policy.delay(failures, null, wire.noise()), MAX_WAIT_S.seconds)
            failures += 1
            resumed = lastId != null
            delay(wait)
            return false
        }
    }

    private sealed interface Connection {
        data object Done : Connection

        data object Expired : Connection

        data object Dropped : Connection

        data class Retry(
            val error: ProviderError,
        ) : Connection

        data class Refused(
            val failure: CloudException,
        ) : Connection
    }

    public companion object {
        /** The one host a request goes to, the backend's own. */
        public const val API: String = "https://api.cursor.com"

        /** No detail beyond name and version, so a request says nothing about the machine or the user. */
        public const val AGENT: String = "cox/$COX_VERSION"

        private const val MAX_WAIT_S = 60
        private const val ACCEPT = "accept"
        private const val LAST_EVENT_ID = "last-event-id"
        private const val EVENT_STREAM = "text/event-stream"
        private const val EMPTY_BODY = "{}"
        private const val MESSAGE = "message"
        private const val STATUS = "status"
        private const val ID_MAX_SHOWN = 40
        private const val ID_PUNCTUATION = "-_."

        // Ids come from Cursor: one with `/` or `?` would send the request somewhere else.
        internal fun id(text: String): String {
            val ok =
                text.isNotEmpty() &&
                    text != "." &&
                    text != ".." &&
                    text.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in ID_PUNCTUATION }
            if (!ok) throw CloudException(CloudError.InvalidId(text.take(ID_MAX_SHOWN)))
            return text
        }
    }
}

/** The key, the wire and the retries under [CloudClient]: one sensitive header, scrubbed errors, decoded bodies. */
private class Exchange(
    val http: HttpTransport,
    private val key: String,
    val policy: RetryPolicy,
    val noise: () -> Double,
) {
    private val auth = Credentials.bearer(key)

    fun call(
        path: String,
        body: String? = null,
        extra: List<Header> = emptyList(),
    ): HttpCall {
        val headers = listOf(auth, Header(USER_AGENT, CloudClient.AGENT)) + extra
        return HttpCall("${CloudClient.API}$path", headers, body, TIMEOUT_S)
    }

    // A server that echoes the request back must not echo the key into an error.
    fun scrub(text: String): String = text.replace(key, REDACTED)

    fun scrubbed(error: ProviderError): ProviderError =
        if (error is ProviderError.BadRequest) ProviderError.BadRequest(scrub(error.message)) else error

    suspend fun text(call: HttpCall): String {
        var refused: CloudError? = null
        val body =
            try {
                http.exchange(call) { reply ->
                    if (reply.ok) {
                        reply.text()
                    } else {
                        refused = refusal(reply)
                        ""
                    }
                }
            } catch (failed: ProviderException) {
                throw CloudException(CloudError.Http(scrubbed(failed.error)), failed)
            }
        refused?.let { throw CloudException(it) }
        return body
    }

    private suspend fun refusal(reply: HttpReply): CloudError =
        if (reply.status == GONE) CloudError.StreamExpired else CloudError.Http(scrubbed(reply.failure()))

    fun <T> decode(
        serializer: KSerializer<T>,
        text: String,
    ): T =
        try {
            WireJson.decodeFromString(serializer, text)
        } catch (bad: SerializationException) {
            throw CloudException(CloudError.Decode(scrub(bad.message.orEmpty())), bad)
        }

    suspend fun <T> retried(read: suspend () -> T): T {
        var attempt = 0
        while (true) {
            try {
                return read()
            } catch (failed: CloudException) {
                val error = (failed.error as? CloudError.Http)?.error
                if (error == null || attempt >= policy.maxRetries || !RetryPolicy.retryable(error)) throw failed
                delay(policy.delay(attempt, (error as? ProviderError.RateLimited)?.retryAfter, noise()))
                attempt += 1
            }
        }
    }

    companion object {
        const val GONE = 410
        private const val TIMEOUT_S = 120
        private const val USER_AGENT = "user-agent"
        private const val REDACTED = "[redacted]"
    }
}
