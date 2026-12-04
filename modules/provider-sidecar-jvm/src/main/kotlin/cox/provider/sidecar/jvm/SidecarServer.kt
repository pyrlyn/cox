package cox.provider.sidecar.jvm

import cox.jsonrpc.Peer
import cox.jsonrpc.RequestHandler
import cox.jsonrpc.RpcError
import cox.jsonrpc.RpcException
import cox.protocol.ProviderException
import cox.provider.sidecar.EventParams
import cox.provider.sidecar.InitializeResult
import cox.provider.sidecar.OpenParams
import cox.provider.sidecar.OpenResult
import cox.provider.sidecar.SidecarProtocol
import cox.provider.sidecar.StreamParams
import cox.provider.sidecar.StreamResult
import io.ktor.client.HttpClient
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * The sidecar's side of the wire: `initialize`, `provider/open` and `provider/stream`. A call's events go out as
 * notifications while it runs; its answer is how it ended, a vendor failure included, so that only a broken
 * request is a JSON-RPC error.
 */
internal class SidecarServer(
    private val http: HttpClient,
) : RequestHandler {
    private lateinit var peer: Peer
    private val sections = ConcurrentHashMap<String, OpenedSection>()
    private val next = AtomicLong()

    fun attach(peer: Peer) {
        this.peer = peer
    }

    override suspend fun handle(
        method: String,
        params: JsonObject?,
    ): JsonElement =
        when (method) {
            SidecarProtocol.INITIALIZE -> {
                encode(
                    InitializeResult.serializer(),
                    InitializeResult(SidecarProtocol.VERSION, KOOG),
                )
            }

            SidecarProtocol.OPEN -> {
                open(decode(OpenParams.serializer(), params))
            }

            SidecarProtocol.STREAM -> {
                stream(decode(StreamParams.serializer(), params))
            }

            else -> {
                throw RpcException(RpcError(RpcError.METHOD_NOT_FOUND, "method not found: $method"))
            }
        }

    override suspend fun notified(
        method: String,
        params: JsonObject?,
    ) {
        // cox sends nothing but cancellations, which the peer handles itself.
    }

    private fun open(params: OpenParams): JsonElement {
        val handle = "h${next.incrementAndGet()}"
        sections[handle] = OpenedSection(params, http)
        return encode(OpenResult.serializer(), OpenResult(handle))
    }

    private suspend fun stream(params: StreamParams): JsonElement {
        val section =
            sections[params.handle]
                ?: throw RpcException(RpcError(RpcError.INVALID_PARAMS, "unknown section ${params.handle}"))
        val error =
            try {
                section.stream(params.request).collect { event ->
                    peer.notify(
                        SidecarProtocol.EVENT,
                        encode(EventParams.serializer(), EventParams(params.stream, event)),
                    )
                }
                null
            } catch (e: ProviderException) {
                e.error
            }
        return encode(StreamResult.serializer(), StreamResult(error))
    }

    private companion object {
        // The version the build wrote into the jar, so cox can say which Koog answered.
        val KOOG: String =
            Properties()
                .apply { SidecarServer::class.java.getResourceAsStream("/cox-sidecar.properties")?.use(::load) }
                .getProperty("koog", "unknown")
    }
}

private fun <T> encode(
    serializer: KSerializer<T>,
    value: T,
): JsonObject = SidecarProtocol.json.encodeToJsonElement(serializer, value) as JsonObject

private fun <T> decode(
    serializer: KSerializer<T>,
    params: JsonObject?,
): T =
    try {
        SidecarProtocol.json.decodeFromJsonElement(serializer, params ?: JsonObject(emptyMap()))
    } catch (e: SerializationException) {
        throw RpcException(RpcError(RpcError.INVALID_PARAMS, e.message ?: "malformed params"), e)
    }
