package cox.provider.openai

import cox.models.Api
import cox.models.Capabilities
import cox.models.effortFor
import cox.protocol.Content
import cox.protocol.ProviderError
import cox.protocol.ProviderException
import cox.protocol.Request
import cox.protocol.ToolSpec
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * The body of `POST /chat/completions`, the subset Ollama, vLLM, LM Studio, llama.cpp, OpenRouter, DeepSeek and
 * Gemini's compatible endpoint all speak.
 */
public object ChatRequest {
    /**
     * The JSON body for [request]; [caps] is what the model's entry declares. `reasoning_effort` goes out only when
     * the entry declares the field. Fails with [ProviderError.Unsupported] for a signed thinking block that is not
     * a tool call's signature, and for an image aimed at a model declared text-only.
     */
    public fun body(
        request: Request,
        caps: Capabilities = Capabilities(),
    ): JsonObject {
        refuseImages(request, caps)
        val messages =
            buildList {
                // Chat takes one system message.
                systemText(request)?.let { text ->
                    add(
                        buildJsonObject {
                            put("role", "system")
                            put("content", text)
                        },
                    )
                }
                request.messages.forEach { addAll(ChatMessages(it).fold()) }
            }
        return buildJsonObject {
            put("model", request.model.value)
            put("messages", JsonArray(messages))
            put("stream", true)
            putJsonObject("stream_options") { put("include_usage", true) }
            put("max_tokens", request.maxTokens)
            if (request.tools.isNotEmpty()) put("tools", JsonArray(request.tools.map(::tool)))
            if (request.stopSequences.isNotEmpty()) put("stop", JsonArray(request.stopSequences.map(::JsonPrimitive)))
            effortFor(Api.CHAT, request.effort, caps)?.let { put("reasoning_effort", it.effort.wireName) }
        }
    }

    // The core already holds images back from a model that does not declare them; this is the wire's own refusal,
    // so a model declared text-only never gets a request it would reject after a round trip. Undeclared still sends.
    private fun refuseImages(
        request: Request,
        caps: Capabilities,
    ) {
        val hasImage = request.messages.any { message -> message.content.any { it is Content.Image } }
        if (hasImage && caps.images == false) {
            val feature = "image input (${request.model.value} is declared images = false)"
            throw ProviderException(ProviderError.Unsupported(feature))
        }
    }

    private fun tool(spec: ToolSpec): JsonObject =
        buildJsonObject {
            put("type", "function")
            putJsonObject("function") {
                put("name", spec.name)
                put("description", spec.description)
                put("parameters", spec.inputSchema)
            }
        }
}
