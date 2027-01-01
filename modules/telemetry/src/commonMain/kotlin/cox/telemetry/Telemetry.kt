package cox.telemetry

import cox.protocol.Event
import cox.protocol.EventTap
import cox.protocol.SessionId
import cox.provider.HttpTransport
import kotlinx.coroutines.Dispatchers
import kotlin.coroutines.CoroutineContext
import kotlin.time.Clock

/**
 * One session's export: the events it is offered become spans, and the spans go to the collector in the background.
 * [offer] does a few assignments and returns, as an [EventTap] must; whatever the collector does, the session neither
 * waits for it nor hears of it.
 */
public class Telemetry internal constructor(
    private val exporter: SpanExporter,
    private val fold: SpanFold,
) : EventTap {
    /** Starts sending. Until then spans only queue, so a session that fails to open leaves nothing running. */
    public fun start() {
        exporter.start()
    }

    override fun offer(
        seq: Long,
        event: Event,
    ) {
        fold.see(event)
    }

    /** Ends the spans still open and sends what is left, for a bounded time. Called once the session has ended. */
    public suspend fun close() {
        fold.end()
        exporter.close()
    }

    public companion object {
        /** The export of [session] to [target] over [http], sending on [context]. */
        public fun of(
            session: SessionId,
            names: SpanNames,
            target: OtlpTarget,
            http: HttpTransport,
            context: CoroutineContext = Dispatchers.Default,
        ): Telemetry {
            val exporter = SpanExporter(target, http, context)
            return Telemetry(exporter, SpanFold(session, names, ::unixNanos, exporter::offer))
        }

        private const val NANOS_PER_SECOND = 1_000_000_000L

        private fun unixNanos(): Long =
            Clock.System.now().let { it.epochSeconds * NANOS_PER_SECOND + it.nanosecondsOfSecond }
    }
}
