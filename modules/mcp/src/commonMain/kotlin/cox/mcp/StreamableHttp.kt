package cox.mcp

import cox.jsonrpc.ClosedException
import cox.jsonrpc.RpcTransport
import cox.jsonrpc.text
import cox.protocol.ProviderException
import cox.provider.Header
import cox.provider.HttpCall
import cox.provider.HttpReply
import cox.provider.HttpTransport
import cox.provider.sseFrames
import cox.provider.text
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlin.concurrent.Volatile

/**
 * MCP's Streamable HTTP transport, client side: every message is a POST, and the answer to it comes back as JSON or as
 * an SSE stream that may carry the server's own requests (an elicitation) before the response. [send] returns once
 * the answer's head arrived, so a 401 reaches the caller as [UnauthorizedException]; the body is read in the
 * background while the call goes on, because an elicitation in it needs an answer before the stream ends. The
 * server-to-client GET stream is not opened: cox needs no unsolicited notifications.
 */
internal class StreamableHttp(
    private val url: String,
    private val http: HttpTransport,
    private val bearer: String?,
) : RpcTransport {
    private val scope = CoroutineScope(SupervisorJob())
    private val inbox = Channel<JsonObject>(Channel.UNLIMITED)

    @Volatile private var session: String? = null

    @Volatile private var protocol: String? = null

    override suspend fun send(message: JsonObject) {
        val head = CompletableDeferred<Unit>()
        scope.launch {
            try {
                http.exchange(call(message)) { reply -> if (opened(reply, head)) deliver(reply) }
            } catch (e: ProviderException) {
                head.completeExceptionally(ClosedException("mcp http: ${e.message}"))
            }
        }
        head.await()
    }

    override suspend fun receive(): JsonObject? = inbox.receiveCatching().getOrNull()

    override suspend fun close() {
        scope.cancel()
        inbox.close()
    }

    private fun call(message: JsonObject): HttpCall {
        val headers =
            listOfNotNull(
                Header("content-type", "application/json"),
                Header("accept", "application/json, text/event-stream"),
                session?.let { Header("mcp-session-id", it) },
                protocol?.let { Header("mcp-protocol-version", it) },
                bearer?.let { Header("authorization", "Bearer $it", sensitive = true) },
            )
        return HttpCall(url, headers, message.toString(), SILENCE_S)
    }

    /** Whether the answer is one to read; a refused one fails [head] with the reason. */
    private fun opened(
        reply: HttpReply,
        head: CompletableDeferred<Unit>,
    ): Boolean {
        val failure =
            when {
                reply.status == UNAUTHORIZED || reply.status == FORBIDDEN -> {
                    UnauthorizedException(
                        reply.headers["www-authenticate"],
                    )
                }

                !reply.ok -> {
                    ClosedException("mcp http: status ${reply.status}")
                }

                else -> {
                    null
                }
            }
        reply.headers["mcp-session-id"]?.let { session = it }
        if (failure != null) head.completeExceptionally(failure) else head.complete(Unit)
        return failure == null
    }

    private suspend fun deliver(reply: HttpReply) {
        if (reply.headers["content-type"].orEmpty().contains("text/event-stream")) {
            reply.body.sseFrames().collect { frame -> parsed(frame.data).forEach { take(it) } }
        } else {
            parsed(reply.text()).forEach { take(it) }
        }
    }

    private fun take(message: JsonObject) {
        // Later requests carry the revision the server settled on in its `initialize` answer.
        (message["result"] as? JsonObject)?.takeIf { it.containsKey("serverInfo") }?.text("protocolVersion")?.let {
            protocol =
                it
        }
        // After close nobody reads any more, and the message has nowhere to go.
        inbox.trySend(message)
    }

    private companion object {
        const val UNAUTHORIZED = 401
        const val FORBIDDEN = 403

        /** The longest silence on an open answer; a tool call may legitimately run for minutes. */
        const val SILENCE_S = 600

        /** The messages in one body: an object, or a batch of them; anything else is nothing. */
        fun parsed(text: String): List<JsonObject> {
            val element: JsonElement? =
                try {
                    text.takeIf { it.isNotBlank() }?.let { Json.parseToJsonElement(it) }
                } catch (_: SerializationException) {
                    null
                }
            return when (element) {
                is JsonObject -> listOf(element)
                is JsonArray -> element.filterIsInstance<JsonObject>()
                else -> emptyList()
            }
        }
    }
}
