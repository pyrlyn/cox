package cox.core

import cox.protocol.Attachment
import cox.protocol.Event
import cox.protocol.Images
import cox.protocol.Level
import cox.protocol.ModelId
import cox.protocol.ToolImage
import cox.protocol.ToolOutput
import cox.protocol.ToolResult

/**
 * The images the tools of one turn return. The fold sends the image a recorded result carries, so one that may not
 * go to the model is taken out before the result is recorded, and a rebuild from the rollout sends the same.
 */
internal class ToolImages(
    private val live: Live,
) {
    private var held = 0
    private var refusing: ModelId? = null

    /** [result] as it is recorded when [model] reads it next; `null` stands for a session that reaches no model. */
    fun admit(
        result: ToolResult,
        model: ModelId?,
    ): ToolResult {
        val image = of(result) ?: return result
        val rest = result.copy(structured = image.rest.structured)
        // A broken image is refused whatever the model takes, as an attached one is.
        val broken = Images.validate(Attachment(name = "", mediaType = image.mediaType, dataB64 = image.dataB64))
        return when {
            broken != null -> {
                val line = "[image dropped: ${broken.describe()}]"
                rest.copy(visible = if (result.visible.isEmpty()) line else "${result.visible}\n$line")
            }

            model != null && live.setup.provider.acceptsImages(model) -> {
                result
            }

            else -> {
                held += 1
                refusing = model
                rest
            }
        }
    }

    /** Says once how many images were held back, because nothing in the results does. */
    suspend fun report() {
        if (held == 0) return
        val model = refusing?.value ?: "the session"
        live.emit(
            Event.Notice(Level.WARN, "$held tool image(s) not sent: $model does not take images on this provider"),
        )
        held = 0
    }

    companion object {
        /** The image [result] carries, or `null`. */
        fun of(result: ToolResult): ToolImage? =
            Images.takeStructured(ToolOutput(result.visible, isError = !result.ok, structured = result.structured))
    }
}
