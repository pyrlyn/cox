package cox.provider.openai

import cox.models.Api
import cox.models.Capabilities
import cox.models.effortFor
import cox.protocol.Content
import cox.protocol.Message
import cox.protocol.Request
import cox.protocol.ToolSpec
import cox.provider.wireText
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * The body of `POST /responses`. Unlike a per-message content array, Responses takes one flat `input` list: each
 * text, image and pointer is a `message` item, a tool use a `function_call`, a tool result a
 * `function_call_output`. The call ids are cox's own, so the server never has to match our results to its ids.
 */
public object ResponsesRequest {
    /**
     * The JSON body for [request]. A signed thinking block from another provider is
     * [cox.protocol.ProviderError.Unsupported]; an unsigned one has nothing to replay and is dropped.
     */
    public fun body(request: Request): JsonObject {
        val input = request.messages.flatMap(::items)
        return buildJsonObject {
            put("model", request.model.value)
            put("input", JsonArray(input))
            put("stream", true)
            put("store", false)
            put("max_output_tokens", request.maxTokens)
            // Responses reads no row capability: every model on it takes an effort.
            effortFor(Api.RESPONSES, request.effort, Capabilities())?.let { wire ->
                putJsonObject("reasoning") { put("effort", wire.effort.wireName) }
            }
            systemText(request)?.let { put("instructions", it) }
            if (request.tools.isNotEmpty()) put("tools", JsonArray(request.tools.map(::tool)))
        }
    }

    private fun items(message: Message): List<JsonObject> =
        message.content.mapNotNull { content ->
            when (content) {
                is Content.Text -> {
                    item(message, JsonPrimitive(content.text))
                }

                is Content.Pointer -> {
                    item(message, JsonPrimitive(content.wireText()))
                }

                is Content.Image -> {
                    item(message, buildJsonArray { add(inputImage(content)) })
                }

                is Content.ToolUse -> {
                    buildJsonObject {
                        put("type", "function_call")
                        put("call_id", content.id.value)
                        put("name", content.name)
                        put("arguments", content.input.toString())
                    }
                }

                is Content.ToolResult -> {
                    buildJsonObject {
                        put("type", "function_call_output")
                        put("call_id", content.callId.value)
                        put("output", content.wireText())
                    }
                }

                is Content.Thinking -> {
                    if (content.signature != null) thinkingReplay()
                    null
                }
            }
        }

    private fun item(
        message: Message,
        content: JsonElement,
    ): JsonObject =
        buildJsonObject {
            put("type", "message")
            put("role", message.role.wire)
            put("content", content)
        }

    // `detail` is the API's own default; the archive sent it explicitly and its snapshots pin it.
    private fun inputImage(image: Content.Image): JsonObject =
        buildJsonObject {
            put("type", "input_image")
            put("detail", "auto")
            put("image_url", image.dataUrl())
        }

    private fun tool(spec: ToolSpec): JsonObject =
        buildJsonObject {
            put("type", "function")
            put("name", spec.name)
            put("description", spec.description)
            put("parameters", spec.inputSchema)
        }
}
