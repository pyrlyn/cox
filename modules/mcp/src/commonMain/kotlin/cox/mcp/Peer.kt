package cox.mcp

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

/** Answers what the far side asks of this end. */
public fun interface RequestHandler {
    /** The result of [method]; an [RpcException] answers with its error instead. */
    public suspend fun handle(
        method: String,
        params: JsonObject?,
    ): JsonElement
}

/**
 * One end of a JSON-RPC connection, the same for client and server: requests out with their answers matched by id,
 * requests in answered by [handler], each in its own coroutine so a slow one holds up nothing else. A request either
 * side cancels is withdrawn with `notifications/cancelled`. When the transport ends, every request still waiting
 * fails with [ClosedException].
 */
internal class Peer(
    private val transport: McpTransport,
    private val scope: CoroutineScope,
    private val handler: RequestHandler,
) {
    private val lock = Mutex()
    private val waiting = HashMap<String, CompletableDeferred<JsonElement>>()
    private val answering = HashMap<String, Job>()
    private var nextId = 0L
    private var ended = false

    /** Runs until the transport ends; then fails every waiting request. */
    val reader: Job =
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

    fun start() {
        reader.start()
    }

    /** Sends [method] and waits for its result; an error answer is an [RpcException]. */
    suspend fun request(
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

    suspend fun notify(
        method: String,
        params: JsonObject? = null,
    ) {
        transport.send(Rpc.notification(method, params))
    }

    /** Ends the connection; the reader then fails whatever still waits. */
    suspend fun close() {
        transport.close()
        reader.cancel()
    }

    private suspend fun withdraw(id: JsonElement) {
        try {
            notify(CANCELLED, buildJsonObject { put("requestId", id) })
        } catch (_: ClosedException) {
            // Nobody left to tell.
        }
    }

    private suspend fun dispatch(message: RpcMessage) {
        when (message) {
            is RpcMessage.Response -> answered(message)
            is RpcMessage.Request -> answer(message)
            is RpcMessage.Notification -> if (message.method == CANCELLED) cancelled(message.params)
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
        val key = params?.get("requestId")?.toString() ?: return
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

    companion object {
        const val CANCELLED = "notifications/cancelled"
    }
}

private suspend fun RequestHandler.reply(request: RpcMessage.Request): JsonObject =
    try {
        Rpc.result(request.id, handle(request.method, request.params))
    } catch (e: RpcException) {
        Rpc.error(request.id, e.error)
    }
