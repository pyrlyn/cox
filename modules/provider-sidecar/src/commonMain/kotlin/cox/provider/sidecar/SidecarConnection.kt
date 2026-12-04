package cox.provider.sidecar

import cox.jsonrpc.ClosedException
import cox.jsonrpc.Peer
import cox.jsonrpc.RequestHandler
import cox.jsonrpc.RpcError
import cox.jsonrpc.RpcException
import cox.jsonrpc.RpcTransport
import cox.protocol.ProviderError
import cox.protocol.ProviderEvent
import cox.protocol.ProviderException
import cox.protocol.Request
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.concurrent.Volatile

/** Starts a sidecar and gives back the connection to it. A sidecar that cannot be started is a [ProviderException]. */
public fun interface SidecarLauncher {
    public suspend fun launch(): RpcTransport
}

/**
 * The one sidecar of this process, started on the first call and started again on the call after it died. Every
 * section is opened once per sidecar and reused; a call's events reach its collector in order. [scope] runs the
 * peer's reader and should be a supervisor: a broken sidecar must not cancel what else runs there.
 */
public class SidecarConnection(
    private val launcher: SidecarLauncher,
    private val scope: CoroutineScope,
) {
    private val lock = Mutex()
    private var live: Live? = null
    private var nextStream = 0L

    /** One call on the section [open]: its events, then the end, or the failure the sidecar reported. */
    public fun stream(
        open: OpenParams,
        request: Request,
    ): Flow<ProviderEvent> =
        flow {
            val sidecar = sidecar()
            val handle = sidecar.handle(open)
            val id = lock.withLock { "s${nextStream++}" }
            val events = sidecar.router.register(id)
            try {
                val result =
                    coroutineScope {
                        val answer =
                            async {
                                try {
                                    sidecar.call(SidecarProtocol.STREAM, StreamParams(handle, id, request))
                                } finally {
                                    events.close()
                                }
                            }
                        for (event in events) emit(event)
                        answer.await()
                    }
                decode(StreamResult.serializer(), result).error?.let { throw ProviderException(it) }
            } finally {
                sidecar.router.forget(id)
            }
        }

    /** Ends the sidecar; the next call starts a new one. */
    public suspend fun close() {
        lock.withLock { live.also { live = null } }?.peer?.close()
    }

    private suspend fun sidecar(): Live =
        lock.withLock {
            live?.takeIf { !it.dead && it.peer.reader.isActive } ?: start().also { live = it }
        }

    private suspend fun start(): Live {
        val router = Router()
        val peer = Peer(launcher.launch(), scope, router, SidecarProtocol.CANCEL)
        peer.start()
        val sidecar = Live(peer, router)
        val answer = sidecar.call(SidecarProtocol.INITIALIZE, InitializeParams(SidecarProtocol.VERSION))
        val version = decode(InitializeResult.serializer(), answer).protocol
        if (version != SidecarProtocol.VERSION) {
            peer.close()
            throw ProviderException(ProviderError.BadRequest("provider sidecar speaks protocol $version"))
        }
        return sidecar
    }

    private class Live(
        val peer: Peer,
        val router: Router,
    ) {
        private val opened = Mutex()
        private val handles = HashMap<OpenParams, String>()

        @Volatile
        var dead = false

        suspend fun handle(open: OpenParams): String =
            opened.withLock {
                handles.getOrPut(open) {
                    decode(OpenResult.serializer(), call(SidecarProtocol.OPEN, open, OpenParams.serializer())).handle
                }
            }

        suspend fun call(
            method: String,
            params: StreamParams,
        ): JsonElement = call(method, params, StreamParams.serializer())

        suspend fun call(
            method: String,
            params: InitializeParams,
        ): JsonElement = call(method, params, InitializeParams.serializer())

        // A sidecar that went away fails the call as the network would, so the retry loop starts a new one; an error
        // answer is a request the sidecar could not take.
        private suspend fun <T> call(
            method: String,
            params: T,
            serializer: KSerializer<T>,
        ): JsonElement =
            try {
                peer.request(method, SidecarProtocol.json.encodeToJsonElement(serializer, params).jsonObject)
            } catch (e: ClosedException) {
                dead = true
                throw ProviderException(ProviderError.Network, e)
            } catch (e: RpcException) {
                throw ProviderException(ProviderError.BadRequest("provider sidecar: ${e.error.message}"), e)
            }
    }

    /** Hands each event notification to the channel of its call. Runs on the peer's reader, so it never blocks. */
    private class Router : RequestHandler {
        private val lock = Mutex()
        private val calls = HashMap<String, Channel<ProviderEvent>>()

        suspend fun register(id: String): Channel<ProviderEvent> =
            Channel<ProviderEvent>(Channel.UNLIMITED).also { lock.withLock { calls[id] = it } }

        suspend fun forget(id: String) {
            lock.withLock { calls.remove(id) }
        }

        // The sidecar asks cox nothing.
        override suspend fun handle(
            method: String,
            params: JsonObject?,
        ): JsonElement = throw RpcException(RpcError(RpcError.METHOD_NOT_FOUND, "method not found: $method"))

        override suspend fun notified(
            method: String,
            params: JsonObject?,
        ) {
            if (method != SidecarProtocol.EVENT || params == null) return
            // A malformed event is dropped rather than thrown: it would end the reader, and with it every call.
            val event =
                try {
                    SidecarProtocol.json.decodeFromJsonElement(EventParams.serializer(), params)
                } catch (_: SerializationException) {
                    return
                }
            lock.withLock { calls[event.stream] }?.trySend(event.event)
        }
    }
}

// An answer the sidecar wrote in a shape cox does not read is a broken sidecar, not a broken request.
private fun <T> decode(
    serializer: KSerializer<T>,
    element: JsonElement,
): T =
    try {
        SidecarProtocol.json.decodeFromJsonElement(serializer, element)
    } catch (e: SerializationException) {
        throw ProviderException(ProviderError.BadRequest("provider sidecar: malformed answer"), e)
    }
