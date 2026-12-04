package cox.mcp

import cox.jsonrpc.ClosedException
import cox.jsonrpc.Peer
import cox.jsonrpc.RpcException
import cox.jsonrpc.RpcTransport
import cox.jsonrpc.flag
import cox.jsonrpc.obj
import cox.jsonrpc.text
import cox.protocol.Tool
import cox.protocol.ToolError
import cox.protocol.ToolException
import cox.protocol.ToolOutput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration

/** One listed MCP tool and the verdict that decided what the model sees. */
public data class ListedTool(
    public val server: String,
    public val name: String,
    public val hash: String,
    public val trust: ToolTrust,
    public val tool: Tool,
)

/**
 * A connected server. Its tools are exposed as `mcp__<server>__<tool>` cox tools that the core gates like any other.
 * A call that fails is an error result the model can read, never a crash; [close] ends the session.
 */
public class McpClient private constructor(
    public val name: String,
    private val peer: Peer,
    private val timeout: Duration,
    private val asking: Asking,
    private val scope: CoroutineScope,
) {
    /** Every tool the server lists, namespaced and, when [deferred], found only through tool search; no trust store. */
    public suspend fun tools(deferred: Boolean): List<Tool> = listed(deferred, null, false).map { it.tool }

    /**
     * The same list as [tools], plus the trust verdict of each tool. [userLayer] is true when the server came from the
     * user's own config: a missing row is then written as the approved baseline. A project `.mcp.json` or a plugin
     * passes `false`, so a missing row stays pending and nothing is written.
     */
    public suspend fun listed(
        deferred: Boolean,
        store: TrustStore?,
        userLayer: Boolean,
    ): List<ListedTool> =
        listAll().mapNotNull { tool ->
            val toolName = tool.text("name") ?: return@mapNotNull null
            val description = tool.text("description").orEmpty()
            val schema = tool.obj("inputSchema") ?: JsonObject(emptyMap())
            val hash = contractHash(toolName, description, schema)
            val trust = trustOf(store, name, toolName, hash, userLayer)
            val listed = McpTool.Listed(toolName, description, schema, tool.obj("annotations"))
            ListedTool(name, toolName, hash, trust, McpTool(this, listed, deferred, trust))
        }

    /** Ends the session; a stdio server's process is stopped with it. */
    public suspend fun close() {
        peer.close()
        scope.cancel()
    }

    private suspend fun listAll(): List<JsonObject> {
        val tools = mutableListOf<JsonObject>()
        var cursor: String? = null
        do {
            val params = cursor?.let { buildJsonObject { put("cursor", JsonPrimitive(it)) } }
            val page =
                try {
                    peer.request(TOOLS_LIST, params) as? JsonObject
                } catch (e: RpcException) {
                    throw McpException(ClientError.Listing(e.message.orEmpty()), e)
                } catch (e: ClosedException) {
                    throw McpException(ClientError.Listing(e.message.orEmpty()), e)
                }
            tools += (page?.get("tools") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            cursor = page?.text("nextCursor")
        } while (cursor != null)
        return tools
    }

    /**
     * Calls [tool]; its deadline stops while the server asks the person something. Cancelling the call aborts those
     * questions, since nobody needs their answers any more.
     */
    internal suspend fun call(
        tool: String,
        arguments: JsonObject?,
    ): ToolOutput {
        val params =
            buildJsonObject {
                put("name", JsonPrimitive(tool))
                arguments?.let { put("arguments", it) }
            }
        return try {
            outputOf(
                within(asking, timeout) { peer.request(TOOLS_CALL, params) } ?: throw ToolException(ToolError.Timeout),
            )
        } catch (e: CancellationException) {
            withContext(NonCancellable) { asking.abortAll() }
            throw e
        } catch (e: RpcException) {
            failed(e)
        } catch (e: ClosedException) {
            failed(e)
        }
    }

    private fun failed(e: Exception): ToolOutput = ToolOutput("mcp server `$name`: ${e.message}", isError = true)

    public companion object {
        private const val TOOLS_LIST = "tools/list"
        private const val TOOLS_CALL = "tools/call"

        /**
         * Handshakes over [transport]. [Auth.ask] is the surface's asker, `null` when nobody can answer;
         * [Auth.opener] opens the URL a URL elicitation names once the person agrees. An [UnauthorizedException] passes
         * through, so an HTTP caller can decide whether anyone is there to log in; any other failure is
         * [ClientError.Handshake].
         */
        public suspend fun fromTransport(
            name: String,
            transport: RpcTransport,
            timeout: Duration,
            auth: Auth = Auth(),
            info: Implementation = Implementation.COX,
        ): McpClient {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val asking = Asking()
            val handler = ClientHandler(name, auth.ask, asking, auth.opener)
            val peer = mcpPeer(transport, scope, handler).also { it.start() }
            var client: McpClient? = null
            try {
                peer.request(INITIALIZE, handler.initialize(info))
                peer.notify(INITIALIZED)
                client = McpClient(name, peer, timeout, asking, scope)
            } catch (e: RpcException) {
                throw McpException(ClientError.Handshake(e.message.orEmpty()), e)
            } catch (e: ClosedException) {
                throw McpException(ClientError.Handshake(e.message.orEmpty()), e)
            } finally {
                // Whatever ended the handshake, a timeout included, the child process must not outlive it.
                if (client == null) {
                    withContext(NonCancellable) { peer.close() }
                    scope.cancel()
                }
            }
            return checkNotNull(client)
        }

        private const val INITIALIZE = "initialize"
        private const val INITIALIZED = "notifications/initialized"
    }
}

/** A `tools/call` result as cox reads it: the text blocks joined, the error flag, the structured content. */
internal fun outputOf(result: JsonElement): ToolOutput {
    val body = result as? JsonObject ?: JsonObject(emptyMap())
    val text =
        (body["content"] as? JsonArray)
            .orEmpty()
            .mapNotNull { block -> (block as? JsonObject)?.takeIf { it.text("type") == "text" }?.text("text") }
            .joinToString("\n")
    return ToolOutput(text, isError = body.flag("isError") ?: false, structured = body["structuredContent"])
}
