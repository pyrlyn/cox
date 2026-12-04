package cox.mcp

import cox.jsonrpc.RequestHandler
import cox.jsonrpc.RpcError
import cox.jsonrpc.RpcException
import cox.jsonrpc.obj
import cox.jsonrpc.text
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** The MCP revision the client asks for: the first with URL elicitation. */
public const val PROTOCOL_VERSION: String = "2025-11-25"

/** Who an end says it is in the handshake. */
public data class Implementation(
    public val name: String,
    public val version: String,
) {
    public companion object {
        /** cox when the caller has no build version at hand (tests, a library user). */
        public val COX: Implementation = Implementation("cox", "unknown")
    }
}

/**
 * What a server may ask of the client. With an [ask], `elicitation/create` reaches the person, form and URL alike,
 * and the handshake declares both; without one, nothing is declared and every elicitation is declined. The MCP Apps
 * extension is never declared and a `ui://` resource is never read: a tool with a UI answers as its UI-less twin.
 */
internal class ClientHandler(
    private val server: String,
    private val ask: Asker?,
    private val asking: Asking,
    private val opener: Opener,
) : RequestHandler {
    override suspend fun handle(
        method: String,
        params: JsonObject?,
    ): JsonElement =
        when (method) {
            PING -> JsonObject(emptyMap())
            ELICIT -> elicit(params ?: JsonObject(emptyMap())).toJson()
            else -> throw RpcException(RpcError(RpcError.METHOD_NOT_FOUND, "method not found: $method"))
        }

    /** The `initialize` parameters this client sends. */
    fun initialize(info: Implementation): JsonObject =
        buildJsonObject {
            put("protocolVersion", JsonPrimitive(PROTOCOL_VERSION))
            put("capabilities", if (ask == null) JsonObject(emptyMap()) else ELICITATION)
            put(
                "clientInfo",
                buildJsonObject {
                    put("name", JsonPrimitive(info.name))
                    put("version", JsonPrimitive(info.version))
                },
            )
        }

    private suspend fun elicit(params: JsonObject): ElicitResult {
        val asker = ask ?: return ElicitResult(ElicitAction.DECLINE)
        return asking.question { answer(asker, params) } ?: ElicitResult(ElicitAction.CANCEL)
    }

    private suspend fun answer(
        asker: Asker,
        params: JsonObject,
    ): ElicitResult {
        val message = params.text("message").orEmpty()
        val url = params.text("url")
        // A request without `mode` is a form: the shape before URL elicitation existed.
        return when (params.text("mode") ?: FORM) {
            FORM -> runForm(asker, server, message, params.obj("requestedSchema") ?: JsonObject(emptyMap()))
            URL -> if (url == null) ElicitResult(ElicitAction.DECLINE) else runUrl(asker, server, message, url, opener)
            else -> ElicitResult(ElicitAction.DECLINE)
        }
    }

    private companion object {
        const val PING = "ping"
        const val ELICIT = "elicitation/create"
        const val FORM = "form"
        const val URL = "url"

        val ELICITATION =
            buildJsonObject {
                put(
                    "elicitation",
                    buildJsonObject {
                        put("form", buildJsonObject { put("schemaValidation", JsonPrimitive(true)) })
                        put("url", JsonObject(emptyMap()))
                    },
                )
            }
    }
}
