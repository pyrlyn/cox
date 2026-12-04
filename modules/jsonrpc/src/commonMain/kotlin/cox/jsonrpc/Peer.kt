package cox.jsonrpc

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlin.coroutines.cancellation.CancellationException

/**
 * One end of a JSON-RPC connection, the same for client and server: requests out with their answers matched by id,
 * requests in answered by [handler], each in its own coroutine so a slow one holds up nothing else, and
 * notifications in handed to [handler] in the order they came. A request either side cancels is withdrawn with
 * [cancelMethod] (MCP's `notifications/cancelled`, ACP's `$/cancel_request`); `null` withdraws nothing. When the
 * transport ends, every request still waiting fails with [ClosedException].
 */
public class Peer(
    private val transport: RpcTransport,
    private val scope: CoroutineScope,
    private val handler: RequestHandler,
    private val cancelMethod: String? = null,
) {
    private val lock = Mutex()
    private val waiting = HashMap<String, CompletableDeferred<JsonElement>>()
    private val answering = HashMap<String, Job>()
    private var nextId = 0L
    private var ended = false

    /** Runs until the transport ends; then fails every waiting request. */
    public val reader: Job =
        scope.launch(start = CoroutineStart.LAZY) {
            try {
                var message = transport.receive()
                while (message != null) {
                    Rpc.parse(message)?.let { dispatch(it) }
                    message = transport.receive()
                }
            } catch (_: ClosedException) {
                // The far side went away mid-message: the same end as a clean close.
            } finally {
                withContext(NonCancellable) { end() }
            }
        }

    /** Starts reading; nothing is answered or delivered before. */
    public fun start() {
        reader.start()
    }

    /** Sends [method] and waits for its result; an error answer is an [RpcException]. */
    public suspend fun request(
        method: String,
        params: JsonObject?,
    ): JsonElement {
        val answer = CompletableDeferred<JsonElement>()
        val id =
            lock.withLock {
                if (ended) throw ClosedException()
                JsonPrimitive(nextId++).also { waiting[it.toString()] = answer }
            }
        try {
            transport.send(Rpc.request(id, method, params))
            return answer.await()
        } catch (e: CancellationException) {
            withContext(NonCancellable) { withdraw(id) }
            throw e
        } finally {
            withContext(NonCancellable) { lock.withLock { waiting.remove(id.toString()) } }
        }
    }

    /** Sends [method] as a notification; throws [ClosedException] once the far side is gone. */
    public suspend fun notify(
        method: String,
        params: JsonObject? = null,
    ) {
        transport.send(Rpc.notification(method, params))
    }

    /** Ends the connection; the reader then fails whatever still waits. */
    public suspend fun close() {
        transport.close()
        reader.cancel()
    }

    private suspend fun withdraw(id: JsonElement) {
        val method = cancelMethod ?: return
        try {
            notify(method, buildJsonObject { put(REQUEST_ID, id) })
        } catch (_: ClosedException) {
            // Nobody left to tell.
        }
    }

    private suspend fun dispatch(message: RpcMessage) {
        when (message) {
            is RpcMessage.Response -> {
                answered(message)
            }

            is RpcMessage.Request -> {
                answer(message)
            }

            is RpcMessage.Notification -> {
                if (message.method == cancelMethod) cancelled(message.params) else handler.notified(message)
            }
        }
    }

    private suspend fun answered(response: RpcMessage.Response) {
        val answer = lock.withLock { waiting.remove(response.id.toString()) } ?: return
        val error = response.error
        if (error !=
            null
        ) {
            answer.completeExceptionally(RpcException(error))
        } else {
            answer.complete(response.result ?: JsonNull)
        }
    }

    private suspend fun answer(request: RpcMessage.Request) {
        val key = request.id.toString()
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    transport.send(handler.reply(request))
                } catch (_: ClosedException) {
                    // The asker hung up; the answer has nowhere to go.
                } finally {
                    withContext(NonCancellable) { lock.withLock { answering.remove(key) } }
                }
            }
        lock.withLock { answering[key] = job }
        job.start()
    }

    private suspend fun cancelled(params: JsonObject?) {
        val key = params?.get(REQUEST_ID)?.toString() ?: return
        lock.withLock { answering[key] }?.cancel()
    }

    private suspend fun end() {
        val (left, running) =
            lock.withLock {
                ended = true
                (waiting.values.toList() to answering.values.toList()).also { waiting.clear() }
            }
        left.forEach { it.completeExceptionally(ClosedException()) }
        running.forEach { it.cancel() }
    }

    private companion object {
        const val REQUEST_ID = "requestId"
    }
}
