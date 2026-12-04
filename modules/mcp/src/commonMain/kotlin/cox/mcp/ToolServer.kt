package cox.mcp

import cox.jsonrpc.RequestHandler
import cox.jsonrpc.RpcError
import cox.jsonrpc.RpcException
import cox.jsonrpc.RpcTransport
import cox.jsonrpc.obj
import cox.jsonrpc.text
import cox.protocol.Archive
import cox.protocol.CallId
import cox.protocol.SessionId
import cox.protocol.Tool
import cox.protocol.ToolCall
import cox.protocol.ToolCx
import cox.protocol.ToolException
import cox.protocol.Workspace
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** Allows or denies a call before it runs: the denial reason, or `null` to run it. */
public fun interface Gate {
    public fun check(call: ToolCall): String?
}

/** Everything a [ToolCx] needs besides the per-call id. */
public class CxTemplate(
    public val workspace: Workspace,
    public val archive: Archive,
    public val session: SessionId,
)

/**
 * cox's tools served over MCP: the wire side of `cox mcp serve`. Which tools are offered, how a call is gated and
 * where its output is archived come from the caller through [Gate] and [CxTemplate], so this module stays below the
 * core; the binary plugs in the permission engine with its `never` policy.
 */
public class ToolServer(
    private val tools: List<Tool>,
    private val gate: Gate,
    private val cx: CxTemplate,
    private val info: Implementation = Implementation.COX,
) {
    /** Serves on [transport] until the client hangs up; the transport is closed on the way out. */
    public suspend fun serve(transport: RpcTransport) {
        try {
            coroutineScope { mcpPeer(transport, this, Handler()).also { it.start() }.reader.join() }
        } finally {
            withContext(NonCancellable) { transport.close() }
        }
    }

    private inner class Handler : RequestHandler {
        override suspend fun handle(
            method: String,
            params: JsonObject?,
        ): JsonElement =
            when (method) {
                "initialize" -> initialized(params)
                "ping" -> JsonObject(emptyMap())
                "tools/list" -> buildJsonObject { put("tools", JsonArray(tools.map { listing(it) })) }
                "tools/call" -> call(params ?: JsonObject(emptyMap()))
                else -> throw RpcException(RpcError(RpcError.METHOD_NOT_FOUND, "method not found: $method"))
            }
    }

    private fun initialized(params: JsonObject?): JsonObject =
        buildJsonObject {
            put("protocolVersion", JsonPrimitive(params?.text("protocolVersion") ?: PROTOCOL_VERSION))
            put("capabilities", buildJsonObject { put("tools", JsonObject(emptyMap())) })
            put(
                "serverInfo",
                buildJsonObject {
                    put("name", JsonPrimitive(info.name))
                    put("version", JsonPrimitive(info.version))
                },
            )
            put("instructions", JsonPrimitive("cox's built-in coding tools, confined to the workspace."))
        }

    private fun listing(tool: Tool): JsonObject {
        val spec = tool.spec
        return buildJsonObject {
            put("name", JsonPrimitive(spec.name))
            put("description", JsonPrimitive(spec.description))
            put("inputSchema", spec.inputSchema as? JsonObject ?: JsonObject(emptyMap()))
        }
    }

    private suspend fun call(params: JsonObject): JsonObject {
        val name = params.text("name").orEmpty()
        val tool =
            tools.firstOrNull { it.spec.name == name }
                ?: throw RpcException(RpcError(RpcError.INVALID_PARAMS, "unknown tool `$name`"))
        val input = params.obj("arguments") ?: JsonObject(emptyMap())
        val call = ToolCall(CallId.new(), name, input, tool.risk(input), tool.subject(input), tool.segments(input))
        val denied = gate.check(call)
        return when {
            denied != null -> result("denied: $denied", isError = true)
            else -> run(tool, call)
        }
    }

    private suspend fun run(
        tool: Tool,
        call: ToolCall,
    ): JsonObject =
        try {
            // Streamed output has no MCP channel; the final text carries it all.
            val output = tool.call(call.input, ToolCx(cx.session, call.id, cx.workspace, cx.archive, output = {}))
            result(output.text, output.isError)
        } catch (e: ToolException) {
            result(e.message.orEmpty(), isError = true)
        }

    private fun result(
        text: String,
        isError: Boolean,
    ): JsonObject =
        buildJsonObject {
            put(
                "content",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("type", JsonPrimitive("text"))
                            put("text", JsonPrimitive(text))
                        },
                    ),
                ),
            )
            put("isError", JsonPrimitive(isError))
        }
}
