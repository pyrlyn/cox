package cox.provider

import cox.protocol.ProviderEvent
import cox.protocol.ProviderException
import cox.protocol.Usage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlin.time.TimeSource

/**
 * The state machine of one streamed answer: SSE frames in, provider events out. A wire keeps everything it knows
 * about its vendor's event names in one of these; it does no I/O, so a recorded stream replays through it without
 * a network. One instance reads one answer.
 */
public interface StreamMachine {
    /**
     * Takes the next frame and returns the events it completes. A frame the wire cannot read, or an error the
     * vendor sent in the stream, is a [ProviderException].
     */
    public fun feed(
        event: String?,
        data: String,
    ): List<ProviderEvent>

    /**
     * The events the end of the body completes. A server may close a stream without closing what it opened in
     * it (a tool call with no finish reason after it); the wire ends those here, so nothing is lost with the body.
     */
    public fun finish(): List<ProviderEvent> = emptyList()

    /** The usage the answer reported, as far as it got. The latency is left for the caller to fill in. */
    public fun usage(): Usage
}

/** Every event of a recorded SSE [body], then its usage: what the live path sends for the same bytes. */
public fun StreamMachine.replay(body: String): List<ProviderEvent> =
    parseSse(body).flatMap { feed(it.event, it.data) } + finish() + ProviderEvent.Usage(usage())

/**
 * One streamed call, one attempt: sends [call], maps a failed answer to its error, reads the body as SSE through
 * a fresh machine, and ends with the usage, its latency measured here. Cancelling the collector drops the
 * connection. Wrap it in [retrying] to try again.
 */
public fun streamed(
    transport: HttpTransport,
    call: HttpCall,
    timeSource: TimeSource = TimeSource.Monotonic,
    machine: () -> StreamMachine,
): Flow<ProviderEvent> =
    flow {
        val started = timeSource.markNow()
        transport.exchange(call) { reply ->
            if (!reply.ok) throw ProviderException(reply.failure())
            val reader = machine()
            reply.body.sseFrames().collect { frame ->
                reader.feed(frame.event, frame.data).forEach { emit(it) }
            }
            reader.finish().forEach { emit(it) }
            val usage = reader.usage().copy(latencyMs = started.elapsedNow().inWholeMilliseconds)
            emit(ProviderEvent.Usage(usage))
        }
    }
