package cox.tokens

import cox.protocol.Content
import cox.protocol.Request
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlin.math.ceil

/**
 * A size estimate of a request, made with no I/O and no tokenizer. [estimated] is always `true`: this is a
 * stand-in, never shown as a provider's count.
 */
public data class Estimate(
    /** The estimated token count. */
    public val tokens: Int,
    /** Always `true`. */
    public val estimated: Boolean,
)

// UTF-8 bytes per token. No public tokenizer exists for every model, so this is a byte-costed guess, tuned
// against the requests in fixtures/count_tokens: bytes per token run from about 2.9 for dense code to 4.6 for
// English prose, and this is the least bad single constant across that spread.
private const val BYTES_PER_TOKEN = 3.8

// Tokens charged per JSON key anywhere in a tool's input schema, nested keywords included: about what a key costs
// once the schema is rendered into the tool definition the model sees.
private const val TOKENS_PER_SCHEMA_KEY = 5L

// Per-message overhead (the role wrapper and block framing). Kept at 1: anything larger outweighs the byte term
// on a one-message request.
private const val TOKENS_PER_MESSAGE = 1L

/**
 * What one image is charged. An image is billed by pixel area and sizing one would mean decoding it; the
 * provider's reported usage corrects this flat guess.
 */
public const val IMAGE_TOKEN_ESTIMATE: Long = 1600L

// Every rendered piece is followed by one newline.
private const val SEPARATOR_BYTES = 1L

/**
 * The size of [request]: the UTF-8 bytes of its text divided by a bytes-per-token constant, plus a charge per
 * schema key of every tool, per message and per image. Saturates instead of wrapping.
 */
public fun estimate(request: Request): Estimate {
    val schemaKeys = request.tools.sumOf { countJsonKeys(it.inputSchema) }
    val images = request.messages.sumOf { message -> message.content.count { it is Content.Image }.toLong() }
    val tokens =
        ceil(textBytes(request) / BYTES_PER_TOKEN).toLong() +
            schemaKeys * TOKENS_PER_SCHEMA_KEY +
            request.messages.size * TOKENS_PER_MESSAGE +
            images * IMAGE_TOKEN_ESTIMATE
    return Estimate(tokens = tokens.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), estimated = true)
}

// The system text and the message text, as the bytes a model reads. Tool schemas are left out: they are charged
// per key, so a large schema is never rendered on every budget check. Images have no text.
private fun textBytes(request: Request): Long {
    val system = request.system.sumOf { utf8Bytes(it.text) + SEPARATOR_BYTES }
    val messages =
        request.messages.sumOf { message ->
            message.content.sumOf { content ->
                when (content) {
                    is Content.Text -> utf8Bytes(content.text) + SEPARATOR_BYTES
                    is Content.Thinking -> utf8Bytes(content.text) + SEPARATOR_BYTES
                    is Content.ToolUse -> utf8Bytes(content.input.toString()) + SEPARATOR_BYTES
                    is Content.ToolResult -> utf8Bytes(content.content) + SEPARATOR_BYTES
                    is Content.Pointer -> utf8Bytes(content.summary) + SEPARATOR_BYTES
                    is Content.Image -> 0L
                }
            }
        }
    return system + messages
}

private fun utf8Bytes(text: String): Long = text.encodeToByteArray().size.toLong()

/** Every JSON object key, at any depth. Arrays are walked and add nothing themselves. */
internal fun countJsonKeys(element: JsonElement): Long =
    when (element) {
        is JsonObject -> element.size + element.values.sumOf { countJsonKeys(it) }
        is JsonArray -> element.sumOf { countJsonKeys(it) }
        else -> 0L
    }
