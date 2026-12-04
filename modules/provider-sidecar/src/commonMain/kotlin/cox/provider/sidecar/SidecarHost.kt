package cox.provider.sidecar

import cox.protocol.Provider
import cox.protocol.ProviderEvent
import cox.protocol.ProviderSection
import cox.protocol.Request
import cox.provider.RetryPolicy
import cox.provider.retrying
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow

/** The provider sidecar of this process: what a session puts its provider sections on. */
public class SidecarHost(
    launcher: SidecarLauncher,
    scope: CoroutineScope,
) {
    private val connection = SidecarConnection(launcher, scope)

    /**
     * [native] with its calls made by the sidecar on [wire]. Everything else stays [native]'s (id, capabilities,
     * images, token counts), so the two engines cannot disagree about what the section is.
     */
    public fun over(
        native: Provider,
        wire: SidecarWire,
        section: ProviderSection,
        apiKey: String?,
    ): Provider = SidecarProvider(native, connection, OpenParams(wire, section, apiKey))

    /** Ends the sidecar process. */
    public suspend fun close(): Unit = connection.close()
}

/** A [Provider] whose calls go to the sidecar, one attempt each, retried here as the native wires retry. */
internal class SidecarProvider(
    private val native: Provider,
    private val connection: SidecarConnection,
    private val open: OpenParams,
) : Provider by native {
    private val retry = RetryPolicy(maxRetries = open.section.maxRetries)

    override fun stream(request: Request): Flow<ProviderEvent> = retrying(retry) { connection.stream(open, request) }
}
