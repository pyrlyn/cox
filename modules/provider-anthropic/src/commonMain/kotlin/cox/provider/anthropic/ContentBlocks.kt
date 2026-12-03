package cox.provider.anthropic

import cox.protocol.Content
import cox.protocol.Message
import cox.protocol.ModelId
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

// Each block is written with its keys in the order cox has always sent them: the bytes are part of the
// cache-stable prefix, so a reordering would cost a cache miss on the next call.

/**
 * One message's content blocks. Several tool results in one user message stay several `tool_result` blocks in
 * that message, which is how Anthropic wants a parallel tool batch answered.
 */
internal fun Message.blocks(
    model: ModelId,
    thinkingModel: ModelId?,
): List<JsonObject> =
    content.mapNotNull { block ->
        when (block) {
            is Content.Text -> {
                textBlock(block.text)
            }

            is Content.ToolUse -> {
                toolUseBlock(block)
            }

            is Content.ToolResult -> {
                toolResultBlock(block)
            }

            is Content.Image -> {
                imageBlock(block)
            }

            // Microcompaction: the model sees the summary and the id it can pass to `expand`, never the bytes.
            is Content.Pointer -> {
                textBlock("[archived: ${block.summary}; expand ${block.archive.id.value}]")
            }

            // A signature is bound to the model that produced it: replayed to another model it is at best ignored
            // and at worst a 400, so a block survives a model switch, or unknown provenance, only by being dropped.
            is Content.Thinking -> {
                block.signature
                    ?.takeIf { thinkingModel == model }
                    ?.let { thinkingBlock(block.text, it) }
            }
        }
    }

internal fun textBlock(text: String): JsonObject =
    buildJsonObject {
        put("type", "text")
        put("text", text)
    }

// The input goes out as stored, object or not: core keeps an input that was not valid JSON as `null`, and it is
// not this wire's to rewrite.
private fun toolUseBlock(block: Content.ToolUse): JsonObject =
    buildJsonObject {
        put("type", "tool_use")
        put("id", block.id.value)
        put("name", block.name)
        put("input", block.input)
    }

private fun toolResultBlock(block: Content.ToolResult): JsonObject =
    buildJsonObject {
        put("type", "tool_result")
        put("tool_use_id", block.callId.value)
        put("content", block.content)
        put("is_error", block.isError)
    }

// Any media type goes through as given: a type the API learned after this code was written is not cox's to refuse.
private fun imageBlock(block: Content.Image): JsonObject =
    buildJsonObject {
        put("type", "image")
        putJsonObject("source") {
            put("type", "base64")
            put("media_type", block.mediaType)
            put("data", block.dataB64)
        }
    }

private fun thinkingBlock(
    text: String,
    signature: String,
): JsonObject =
    buildJsonObject {
        put("type", "thinking")
        put("thinking", text)
        put("signature", signature)
    }
