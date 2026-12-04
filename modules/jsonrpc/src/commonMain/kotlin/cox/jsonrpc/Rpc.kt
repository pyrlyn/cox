package cox.jsonrpc

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** One JSON-RPC 2.0 message as MCP and ACP use them: no batches, ids that are numbers or strings. */
public sealed interface RpcMessage {
    /** A call that wants an answer under [id]. */
    public class Request(
        public val id: JsonElement,
        public val method: String,
        public val params: JsonObject?,
    ) : RpcMessage

    /** A call that wants no answer. */
    public class Notification(
        public val method: String,
        public val params: JsonObject?,
    ) : RpcMessage

    /** The answer to the request [id]: either [result] or [error]. */
    public class Response(
        public val id: JsonElement,
        public val result: JsonElement?,
        public val error: RpcError?,
    ) : RpcMessage
}

/** A JSON-RPC error object. */
public data class RpcError(
    public val code: Int,
    public val message: String,
) {
    public companion object {
        public const val PARSE_ERROR: Int = -32700
        public const val INVALID_REQUEST: Int = -32600
        public const val METHOD_NOT_FOUND: Int = -32601
        public const val INVALID_PARAMS: Int = -32602
        public const val INTERNAL_ERROR: Int = -32603

        /** The error a peer answers with when it cannot say more, worded as the JSON-RPC spec names it. */
        public val INTERNAL: RpcError = RpcError(INTERNAL_ERROR, "Internal error")
    }
}

/** The far side answered a request with [error], or this end answers one with it. */
public class RpcException(
    public val error: RpcError,
    cause: Throwable? = null,
) : Exception("${error.message} (${error.code})", cause)

/** The connection ended, or broke, before the answer came. */
public class ClosedException(
    why: String = "connection closed",
    cause: Throwable? = null,
) : Exception(why, cause)

internal object Rpc {
    private const val VERSION = "2.0"

    /** [message] as a message, or `null` when it is not one: a line of log output on stdout is not fatal. */
    fun parse(message: JsonObject): RpcMessage? {
        val method = (message["method"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val id = message["id"]?.takeIf { it != JsonNull }
        val params = message["params"] as? JsonObject
        return when {
            method != null && id != null -> RpcMessage.Request(id, method, params)
            method != null -> RpcMessage.Notification(method, params)
            id != null -> RpcMessage.Response(id, message["result"], errorOf(message["error"]))
            else -> null
        }
    }

    private fun errorOf(element: JsonElement?): RpcError? {
        val error = element as? JsonObject ?: return null
        // A member of the wrong type must fail only this request, not the reader every request waits on.
        val code = (error["code"] as? JsonPrimitive)?.intOrNull ?: RpcError.INTERNAL_ERROR
        return RpcError(code, (error["message"] as? JsonPrimitive)?.contentOrNull.orEmpty())
    }

    fun request(
        id: JsonElement,
        method: String,
        params: JsonObject?,
    ): JsonObject =
        buildJsonObject {
            put("jsonrpc", JsonPrimitive(VERSION))
            put("id", id)
            put("method", JsonPrimitive(method))
            params?.let { put("params", it) }
        }

    fun notification(
        method: String,
        params: JsonObject?,
    ): JsonObject =
        buildJsonObject {
            put("jsonrpc", JsonPrimitive(VERSION))
            put("method", JsonPrimitive(method))
            params?.let { put("params", it) }
        }

    fun result(
        id: JsonElement,
        result: JsonElement,
    ): JsonObject =
        buildJsonObject {
            put("jsonrpc", JsonPrimitive(VERSION))
            put("id", id)
            put("result", result)
        }

    fun error(
        id: JsonElement,
        error: RpcError,
    ): JsonObject =
        buildJsonObject {
            put("jsonrpc", JsonPrimitive(VERSION))
            put("id", id)
            put(
                "error",
                buildJsonObject {
                    put("code", JsonPrimitive(error.code))
                    put("message", JsonPrimitive(error.message))
                },
            )
        }
}
