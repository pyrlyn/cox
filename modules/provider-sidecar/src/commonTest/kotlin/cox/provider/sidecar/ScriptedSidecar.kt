package cox.provider.sidecar

import cox.jsonrpc.ChannelTransport
import cox.jsonrpc.Peer
import cox.jsonrpc.RequestHandler
import cox.jsonrpc.RpcError
import cox.jsonrpc.RpcException
import cox.jsonrpc.RpcTransport
import cox.protocol.Effort
import cox.protocol.Job
import cox.protocol.ModelId
import cox.protocol.ProviderEvent
import cox.protocol.Request
import cox.protocol.Thinking
import cox.protocol.Tier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

internal fun sampleRequest(): Request =
    Request(
        tier = Tier.CODE,
        job = Job.Main,
        model = ModelId("m"),
        system = emptyList(),
        tools = emptyList(),
        messages = emptyList(),
        effort = Effort.HIGH,
        maxTokens = 1024,
        thinking = Thinking.OFF,
        cacheBreakpoints = emptyList(),
        stopSequences = emptyList(),
    )

/** What a scripted call can do: send its events, then answer, or crash the sidecar instead. */
internal class ScriptedCall(
    private val peer: Peer,
    private val stream: String,
    /** Which start of the sidecar this call reached, from 1. */
    val launch: Int,
) {
    suspend fun send(event: ProviderEvent) {
        peer.notify(SidecarProtocol.EVENT, encode(EventParams.serializer(), EventParams(stream, event)))
    }

    /** The sidecar dies mid-call, as a JVM killed by the OS would. */
    suspend fun crash(): Nothing {
        peer.close()
        awaitCancellation()
    }
}

/**
 * A sidecar in this process: answers `initialize` with [protocol], `provider/open` with a fresh handle, and each
 * `provider/stream` by running [script]. It records what it was asked.
 */
internal class ScriptedSidecar(
    private val scope: CoroutineScope,
    private val protocol: Int = SidecarProtocol.VERSION,
    private val script: suspend ScriptedCall.() -> StreamResult,
) : SidecarLauncher {
    var launches = 0
    val opened = mutableListOf<OpenParams>()
    val streamed = mutableListOf<StreamParams>()

    override suspend fun launch(): RpcTransport {
        launches += 1
        val (near, far) = ChannelTransport.pair()
        val handler = Handler(launches)
        Peer(far, scope, handler, SidecarProtocol.CANCEL).also { handler.peer = it }.start()
        return near
    }

    private inner class Handler(
        private val launch: Int,
    ) : RequestHandler {
        lateinit var peer: Peer

        override suspend fun handle(
            method: String,
            params: JsonObject?,
        ): JsonElement {
            val body = params ?: JsonObject(emptyMap())
            return when (method) {
                SidecarProtocol.INITIALIZE -> {
                    encode(InitializeResult.serializer(), InitializeResult(protocol, "test"))
                }

                SidecarProtocol.OPEN -> {
                    opened += decode(OpenParams.serializer(), body)
                    encode(OpenResult.serializer(), OpenResult("h${opened.size}"))
                }

                SidecarProtocol.STREAM -> {
                    val call = decode(StreamParams.serializer(), body).also { streamed += it }
                    encode(StreamResult.serializer(), ScriptedCall(peer, call.stream, launch).script())
                }

                else -> {
                    throw RpcException(RpcError(RpcError.METHOD_NOT_FOUND, method))
                }
            }
        }
    }
}

private fun <T> encode(
    serializer: KSerializer<T>,
    value: T,
): JsonObject = SidecarProtocol.json.encodeToJsonElement(serializer, value).jsonObject

private fun <T> decode(
    serializer: KSerializer<T>,
    body: JsonObject,
): T = SidecarProtocol.json.decodeFromJsonElement(serializer, body)
