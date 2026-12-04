package cox.acp

import cox.jsonrpc.text
import cox.protocol.Attachment
import cox.protocol.Images
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** A prompt's text, its blocks joined by newlines, and the images that came with it. */
internal data class PromptParts(
    val text: String,
    val attachments: List<Attachment>,
)

/**
 * Prompt text and image attachments out of ACP content blocks. An image that fails [Images.validate] becomes a text
 * note saying why, not a failed prompt; one given only by `uri` would need fetching and stays unsupported, as does
 * every other kind of block.
 */
internal fun promptParts(prompt: List<JsonElement>): PromptParts {
    val lines = ArrayList<String>()
    val attachments = ArrayList<Attachment>()
    for (block in prompt) {
        val obj = block as? JsonObject
        when (obj?.text("type")) {
            "text" -> lines += obj.text("text").orEmpty()
            "image" -> image(obj, attachments)?.let { lines += it }
            else -> lines += "[unsupported content block]"
        }
    }
    return PromptParts(lines.joinToString("\n"), attachments)
}

/** Adds the image to [attachments]; the note that stands for it instead when it cannot be one. */
private fun image(
    block: JsonObject,
    attachments: MutableList<Attachment>,
): String? {
    val data = block.text("data").orEmpty()
    if (data.isEmpty()) return "[unsupported content block: image by uri]"
    val name = block.text("uri") ?: "image ${attachments.size + 1}"
    val attachment = Attachment(name, block.text("mimeType").orEmpty(), data)
    val error = Images.validate(attachment)
    if (error == null) attachments += attachment
    return error?.let { "[image \"$name\" dropped: ${it.describe()}]" }
}
