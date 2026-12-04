package cox.provider.sidecar.jvm

import ai.koog.http.client.ktor.KtorKoogHttpClient
import cox.protocol.ProviderEvent
import cox.protocol.ProviderException
import cox.protocol.Request
import cox.provider.sidecar.OpenParams
import io.ktor.client.HttpClient
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** A provider section cox opened: its key and headers, set once, and the calls made on it. */
internal class OpenedSection(
    private val open: OpenParams,
    http: HttpClient,
) {
    private val wire = Wire.of(open.wire)
    private val timeout = open.section.timeoutS.seconds.inWholeMilliseconds
    private val client =
        KtorKoogHttpClient.Factory(http).create(
            clientName = "cox-${open.wire.name.lowercase()}",
            baseUrl = open.section.baseUrl,
            headers = wire.headers(open),
            connectTimeoutMillis = timeout,
            socketTimeoutMillis = timeout,
        )

    /** One call, made once: cox retries it, so a failure here is final. */
    fun stream(request: Request): Flow<ProviderEvent> =
        flow {
            val tap = wire.tap()
            val model = wire.model(request)
            val tapped = TappedHttpClient(client, { wire.patch(it, request, open.section) }, tap)
            val koog = wire.client(tapped, model, open.section)
            val frames = Frames(tap)
            val started = TimeSource.Monotonic.markNow()
            koog
                .executeStreaming(Prompts.of(request, wire.openAi, wire.params(request)), model, Prompts.tools(request))
                // Only what Koog threw: a failure of the collector below is its own.
                .catch { throw ProviderException(Failures.of(it, tap), it) }
                .collect { frame -> frames.map(frame).forEach { emit(it) } }
            // Koog ends a stream with no end frame in an exception, so a stop came before this.
            emit(frames.finish(started.elapsedNow()))
        }
}
