package cox.acp

import cox.jsonrpc.Peer
import cox.jsonrpc.RequestHandler
import cox.jsonrpc.RpcError
import cox.jsonrpc.RpcException
import cox.jsonrpc.RpcTransport
import cox.jsonrpc.flag
import cox.jsonrpc.obj
import cox.jsonrpc.text
import cox.protocol.SessionId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The ACP server over cox sessions: `initialize`, `authenticate`, `session/new`, `session/load`, `session/prompt`
 * and `session/cancel`, one event stream per session. Every request runs in its own coroutine, so a prompt that
 * waits for its turn holds up neither `session/cancel` nor the client's answers to permission requests.
 */
public class AcpServer(
    private val factory: SessionFactory,
) {
    /** Serves the client on [transport] until it goes away, then closes every session it opened. */
    public suspend fun serve(transport: RpcTransport): Unit =
        coroutineScope {
            val connection = Connection(factory, transport, this)
            try {
                connection.run()
            } finally {
                withContext(NonCancellable) { connection.closeAll() }
            }
        }
}

private class Connection(
    private val factory: SessionFactory,
    transport: RpcTransport,
    private val scope: CoroutineScope,
) : RequestHandler {
    private val peer = Peer(transport, scope, this, Methods.CANCEL_REQUEST)
    private val lock = Mutex()
    private val sessions = HashMap<String, LiveSession>()
    private var clientFs = false
    private var clientTerminal = false

    suspend fun run() {
        peer.start()
        peer.reader.join()
    }

    suspend fun closeAll() {
        val open = lock.withLock { sessions.values.toList().also { sessions.clear() } }
        open.forEach { it.close() }
    }

    override suspend fun handle(
        method: String,
        params: JsonObject?,
    ): JsonElement {
        val args = params ?: JsonObject(emptyMap())
        return when (method) {
            Methods.INITIALIZE -> initialize(args)

            // No authentication: cox trusts the local client, as the terminal and headless surfaces do.
            Methods.AUTHENTICATE -> JsonObject(emptyMap())

            Methods.SESSION_NEW -> newSession(args)

            Methods.SESSION_LOAD -> loadSession(args)

            Methods.SESSION_PROMPT -> live(args).prompt(args.list("prompt"))

            else -> throw RpcException(RpcError(RpcError.METHOD_NOT_FOUND, "method not found: $method"))
        }
    }

    override suspend fun notified(
        method: String,
        params: JsonObject?,
    ) {
        if (method != Methods.SESSION_CANCEL) return
        val id = params?.text(SESSION_ID) ?: return
        lock.withLock { sessions[id] }?.cancel()
    }

    private suspend fun initialize(params: JsonObject): JsonElement {
        val caps = params.obj("clientCapabilities") ?: JsonObject(emptyMap())
        val fs = caps.obj("fs") ?: JsonObject(emptyMap())
        lock.withLock {
            clientFs = fs.flag("readTextFile") == true && fs.flag("writeTextFile") == true
            clientTerminal = caps.flag("terminal") == true
        }
        return INITIALIZED
    }

    private suspend fun newSession(params: JsonObject): JsonElement {
        val cwd = params.text("cwd") ?: throw RpcException(RpcError(RpcError.INVALID_PARAMS, "session/new needs a cwd"))
        val roots = params.list("additionalDirectories").mapNotNull { (it as? JsonPrimitive)?.content }
        val id = SessionId.new().toString()
        val link = ClientLink(peer, id, cwd)
        val (fs, terminal) = lock.withLock { clientFs to clientTerminal }
        val hosted =
            try {
                factory.create(FactoryRequest(cwd, roots, fs, terminal, link))
            } catch (e: FactoryException) {
                throw RpcException(RpcError.INTERNAL, e)
            }
        val live = LiveSession(hosted, link, cwd)
        lock.withLock { sessions[id] = live }
        live.start(scope)
        return buildJsonObject { put(SESSION_ID, id) }
    }

    // A session lives as long as the server: the live one keeps its whole history, and one the server never
    // opened (or opened before a restart) is an error rather than an empty session.
    private suspend fun loadSession(params: JsonObject): JsonElement {
        val live = live(params)
        if (live.cwd != params.text("cwd")) throw RpcException(RpcError.INTERNAL)
        return JsonObject(emptyMap())
    }

    private suspend fun live(params: JsonObject): LiveSession {
        val id = params.text(SESSION_ID)
        return lock.withLock { sessions[id] } ?: throw RpcException(RpcError.INTERNAL)
    }

    private companion object {
        const val SESSION_ID = "sessionId"

        val INITIALIZED =
            buildJsonObject {
                put("protocolVersion", PROTOCOL_VERSION)
                put(
                    "agentCapabilities",
                    buildJsonObject {
                        put("loadSession", true)
                        // An image block in a prompt becomes an attachment.
                        put(
                            "promptCapabilities",
                            buildJsonObject {
                                put("image", true)
                                put("audio", false)
                                put("embeddedContext", false)
                            },
                        )
                        put(
                            "mcpCapabilities",
                            buildJsonObject {
                                put("http", false)
                                put("sse", false)
                            },
                        )
                    },
                )
                put("authMethods", JsonArray(emptyList()))
            }
    }
}
