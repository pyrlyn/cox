package cox.acp

import cox.core.Outcome
import cox.jsonrpc.ClosedException
import cox.jsonrpc.LineTransport
import cox.jsonrpc.Peer
import cox.jsonrpc.RequestHandler
import cox.jsonrpc.RpcError
import cox.jsonrpc.RpcException
import cox.jsonrpc.obj
import cox.jsonrpc.text
import cox.protocol.CallId
import cox.protocol.Event
import cox.protocol.ExternalAgent
import cox.protocol.ItemId
import cox.protocol.ItemKind
import cox.protocol.Risk
import cox.protocol.ToolCall
import cox.protocol.TurnId
import cox.protocol.Usage
import cox.sanitize.sanitize
import cox.session.AcpAgents
import cox.session.AcpHost
import cox.session.AgentLaunch
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** cox's ACP client for a plugin's `acp` external agents, which a surface hands its session as a stand-in. */
public object AcpAgentDrivers : AcpAgents {
    override fun driver(
        launch: AgentLaunch,
        host: AcpHost,
    ): ExternalAgent = AcpAgent(launch, host)
}

/**
 * `mode = "acp"`: cox is the ACP client of the agent's CLI for one turn, `initialize`, `session/new` and one
 * `session/prompt` on its stdio, and the agent's message chunks become the turn's answer. Its plans, thoughts and its
 * own tool calls stay the agent's business, run inside its sandboxed process.
 *
 * Everything the agent sends is untrusted. The client offers no file system methods and no terminal, so the agent
 * works with its own tools under its sandbox; what it asks with `session/request_permission` is judged by the
 * session's permission engine, and an ask cannot reach the user from here, so it is refused.
 */
internal class AcpAgent(
    private val agent: AgentLaunch,
    private val host: AcpHost,
) : ExternalAgent {
    override val name: String get() = agent.name

    override suspend fun turn(
        turn: TurnId,
        prompt: String,
        emit: suspend (Event) -> Unit,
    ): Usage? {
        val process = agent.start()
        val answer = StringBuilder()
        coroutineScope {
            val peer = Peer(LineTransport(process), this, Client(answer), Methods.CANCEL_REQUEST)
            peer.start()
            try {
                converse(peer, prompt)
            } catch (failed: RpcException) {
                throw agent.failure(withTail(failed.error.message, process.stderrTail()), failed)
            } catch (closed: ClosedException) {
                throw agent.failure(withTail("it closed before it answered", process.stderrTail()), closed)
            } finally {
                // Closing the pipe kills the agent and everything it started, however the turn ends.
                withContext(NonCancellable) { peer.close() }
            }
        }
        if (answer.isNotEmpty()) {
            val item = ItemId.new()
            emit(Event.ItemStarted(item, ItemKind.AssistantMessage(answer.toString())))
            emit(Event.ItemDone(item))
        }
        // The documented `session/prompt` answer carries no token counts, and they are never estimated.
        return null
    }

    private suspend fun converse(
        peer: Peer,
        prompt: String,
    ) {
        peer.request(
            Methods.INITIALIZE,
            buildJsonObject {
                put("protocolVersion", PROTOCOL_VERSION)
                putJsonObject("clientCapabilities") {
                    putJsonObject("fs") {
                        put("readTextFile", false)
                        put("writeTextFile", false)
                    }
                    put("terminal", false)
                }
            },
        )
        val created =
            peer.request(
                Methods.SESSION_NEW,
                buildJsonObject {
                    put("cwd", host.cwd)
                    putJsonArray("mcpServers") {}
                },
            )
        val session =
            (created as? JsonObject)?.text("sessionId") ?: throw agent.failure("session/new gave no sessionId")
        peer.request(
            Methods.SESSION_PROMPT,
            buildJsonObject {
                put("sessionId", session)
                putJsonArray("prompt") { add(textBlock(prompt)) }
            },
        )
    }

    // What the agent asks of cox: only a permission; its updates feed the answer.
    private inner class Client(
        private val answer: StringBuilder,
    ) : RequestHandler {
        override suspend fun handle(
            method: String,
            params: JsonObject?,
        ): JsonElement =
            when (method) {
                Methods.REQUEST_PERMISSION -> permission(params ?: JsonObject(emptyMap()))

                else -> throw RpcException(
                    RpcError(RpcError.METHOD_NOT_FOUND, "cox offers $method to no external agent"),
                )
            }

        override suspend fun notified(
            method: String,
            params: JsonObject?,
        ) {
            val update = params?.obj("update")?.takeIf { method == Methods.SESSION_UPDATE } ?: return
            val content = update.obj("content")
            if (update.text(Updates.KIND) == Updates.AGENT_MESSAGE && content?.text("type") == "text") {
                answer.append(content.text("text").orEmpty())
            }
        }
    }

    private fun permission(request: JsonObject): JsonObject {
        val call = toolCall(request.obj("toolCall") ?: JsonObject(emptyMap()))
        // The engine's verdict, never more: an ask has no route to the user from inside a turn, so it is refused.
        val allowed = host.permission.decide(call, host.mode, host.approval, host.sandbox, emptyList()) is Outcome.Allow
        val wanted = if (allowed) listOf(ALLOW_ONCE) else listOf(REJECT_ONCE, REJECT_ALWAYS)
        val options = request.list("options").mapNotNull { it as? JsonObject }
        val chosen = wanted.firstNotNullOfOrNull { kind -> options.firstOrNull { it.text("kind") == kind } }
        return buildJsonObject {
            putJsonObject("outcome") {
                val id = chosen?.text("optionId")
                if (id == null) {
                    put("outcome", "cancelled")
                } else {
                    put("outcome", "selected")
                    put("optionId", id)
                }
            }
        }
    }

    // The cox call an agent's permission request stands for, rated by its ACP kind as the update fold rates a call.
    private fun toolCall(fields: JsonObject): ToolCall {
        val (tool, risk) = kindTool(fields.text("kind"))
        val location = (fields.list("locations").firstOrNull() as? JsonObject)?.text("path")
        val path = location?.let { if (it.startsWith("/")) it else "${host.cwd}/$it" }
        val input = fields["rawInput"] ?: JsonObject(emptyMap())
        val command = ((input as? JsonObject)?.get("command") as? JsonPrimitive)?.takeIf { it.isString }?.content
        val raw = (if (risk == Risk.EXEC) command ?: path else path ?: command) ?: fields.text("title").orEmpty()
        val subject = sanitize(raw)
        // Judged as `bash`, so matched command by command like cox's own.
        val segments = if (tool == BASH) host.segments(subject) else null
        return ToolCall(CallId.new(), tool, input, risk, subject, segments)
    }

    private companion object {
        const val BASH = "bash"
        const val ALLOW_ONCE = "allow_once"
        const val REJECT_ONCE = "reject_once"
        const val REJECT_ALWAYS = "reject_always"

        fun withTail(
            message: String,
            tail: String,
        ): String = if (tail.isBlank()) message else "$message: ${tail.trim()}"
    }
}
