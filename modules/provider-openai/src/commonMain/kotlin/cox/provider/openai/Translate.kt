package cox.provider.openai

import cox.protocol.Content
import cox.protocol.ProviderError
import cox.protocol.ProviderException
import cox.protocol.Request
import cox.protocol.Role

// What both request translators write the same way.

private const val SYSTEM_SEPARATOR = "\n\n"

/** The system blocks as one text, or `null` when there are none. */
internal fun systemText(request: Request): String? =
    request.system.takeIf { it.isNotEmpty() }?.joinToString(SYSTEM_SEPARATOR) { it.text }

/** Text blocks folded into one message are separated the way the system blocks are. */
internal fun StringBuilder.appendBlock(text: String) {
    if (isNotEmpty()) append(SYSTEM_SEPARATOR)
    append(text)
}

// Neither wire has an error flag on a tool result, so the flag travels in the text.
internal fun Content.ToolResult.wireText(): String = if (isError) "Error: $content" else content

// Microcompaction: the model sees the summary and the id it can expand.
internal fun Content.Pointer.wireText(): String = "[archived: $summary; expand ${archive.id}]"

internal fun Content.Image.dataUrl(): String = "data:$mediaType;base64,$dataB64"

internal val Role.wire: String
    get() =
        when (this) {
            Role.USER -> "user"
            Role.ASSISTANT -> "assistant"
        }

/**
 * A signed thinking block these wires cannot replay. Dropping it would silently lose state the model produced, so
 * the request fails instead.
 */
internal fun thinkingReplay(): Nothing = throw ProviderException(ProviderError.Unsupported("thinking replay"))
