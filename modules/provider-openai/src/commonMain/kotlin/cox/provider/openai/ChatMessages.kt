package cox.provider.openai

import cox.protocol.Content
import cox.protocol.Message
import cox.provider.wireText
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * One [Message] as Chat messages. Each tool result is its own `role: "tool"` message, since the wire has no batch
 * for them; tool uses join one assistant `tool_calls` message; everything else folds into one content message.
 *
 * A tool call's thought signature (Gemini) is kept by the core as a signed, empty thinking block right before its
 * tool use, and goes back out on that call alone, byte for byte.
 */
internal class ChatMessages(
    private val message: Message,
) {
    private val out = mutableListOf<JsonObject>()
    private val text = StringBuilder()
    private val toolCalls = mutableListOf<JsonObject>()
    private val images = mutableListOf<JsonObject>()
    private var signature: String? = null

    fun fold(): List<JsonObject> {
        message.content.forEachIndexed { at, content -> take(content, message.content.getOrNull(at + 1)) }
        close()
        return out
    }

    private fun take(
        content: Content,
        next: Content?,
    ) {
        when (content) {
            is Content.Text -> text.appendBlock(content.text)
            is Content.Pointer -> text.appendBlock(content.wireText())
            is Content.ToolUse -> toolCalls += toolCall(content)
            is Content.ToolResult -> out += toolResult(content)
            is Content.Image -> images += image(content)
            is Content.Thinking -> thinking(content, next)
        }
    }

    // Unsigned: nothing to replay. Signed: only a tool call's own signature has somewhere to go.
    private fun thinking(
        block: Content.Thinking,
        next: Content?,
    ) {
        val signed = block.signature ?: return
        if (block.text.isNotEmpty() || next !is Content.ToolUse) thinkingReplay()
        signature = signed
    }

    private fun toolCall(use: Content.ToolUse): JsonObject {
        val replayed = signature
        signature = null
        return buildJsonObject {
            put("id", use.id.value)
            put("type", "function")
            putJsonObject("function") {
                put("name", use.name)
                put("arguments", use.input.toString())
            }
            if (replayed != null) put(EXTRA_CONTENT, signatureExtra(replayed))
        }
    }

    private fun toolResult(result: Content.ToolResult): JsonObject =
        buildJsonObject {
            put("role", "tool")
            put("tool_call_id", result.callId.value)
            put("content", result.wireText())
        }

    private fun image(image: Content.Image): JsonObject =
        buildJsonObject {
            put("type", "image_url")
            putJsonObject("image_url") { put("url", image.dataUrl()) }
        }

    // Multimodal content forces the array form of `content`, text first. Images come only in user messages and tool
    // uses only in assistant ones, so the two never meet.
    private fun close() {
        val role = message.role.wire
        when {
            images.isNotEmpty() -> {
                val parts =
                    buildJsonArray {
                        if (text.isNotEmpty()) {
                            add(
                                buildJsonObject {
                                    put("type", "text")
                                    put("text", text.toString())
                                },
                            )
                        }
                        images.forEach { add(it) }
                    }
                out += message(role, parts)
            }

            toolCalls.isNotEmpty() -> {
                out +=
                    buildJsonObject {
                        put("role", "assistant")
                        put("tool_calls", JsonArray(toolCalls))
                        if (text.isNotEmpty()) put("content", text.toString())
                    }
            }

            text.isNotEmpty() || message.content.isEmpty() -> {
                out +=
                    buildJsonObject {
                        put("role", role)
                        put("content", text.toString())
                    }
            }
        }
    }

    private fun message(
        role: String,
        parts: JsonArray,
    ): JsonObject =
        buildJsonObject {
            put("role", role)
            put("content", parts)
        }
}
