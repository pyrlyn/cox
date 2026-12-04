package cox.provider.sidecar.jvm

import cox.protocol.ProviderError
import cox.provider.VendorErrors
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * Reads the stream frames Koog parses, for what its frames leave out: the model, the cache counters, a refusal's
 * reason, an error frame, a Responses tool name. It never changes what Koog sees. Only the Anthropic wire reports
 * the model, as only its native wire does.
 */
internal abstract class Tap {
    var model: String? = null
        protected set
    var cacheRead: Int = 0
        protected set
    var cacheWrite: Int = 0
        protected set
    var refusal: String? = null
        protected set

    /** The failure an error frame reported; it explains the exception Koog throws after it, or the stream's end. */
    var failure: ProviderError? = null
        protected set

    private val names = HashMap<String, String>()

    /** The tool name of the call Koog knows only by [id]. */
    fun toolName(id: String?): String? = id?.let(names::get)

    protected fun named(
        id: String,
        name: String,
    ) {
        names[id] = name
    }

    /** One `data:` payload, before Koog decodes it. */
    fun see(data: String) {
        val frame =
            try {
                Json.parseToJsonElement(data) as? JsonObject
            } catch (_: SerializationException) {
                // Koog fails on it in a moment, with a message of its own.
                null
            }
        frame?.let(::read)
    }

    protected abstract fun read(frame: JsonObject)
}

internal class AnthropicTap : Tap() {
    override fun read(frame: JsonObject) {
        when (frame.text("type")) {
            "message_start" -> {
                val message = frame.obj("message")
                model = model ?: message?.text("model")
                message?.obj("usage")?.let(::usage)
            }

            "message_delta" -> {
                frame.obj("usage")?.let(::usage)
                frame.obj("delta")?.obj("stop_details")?.let { details ->
                    refusal = listOfNotNull(details.text("category"), details.text("explanation")).joinToString(": ")
                }
            }

            "error" -> {
                failure = VendorErrors.anthropic(frame)
            }
        }
    }

    // A later frame repeats the counters; a counter it leaves out keeps its value.
    private fun usage(usage: JsonObject) {
        usage.int("cache_read_input_tokens")?.let { cacheRead = it }
        usage.int("cache_creation_input_tokens")?.let { cacheWrite = it }
    }
}

internal class ResponsesTap : Tap() {
    override fun read(frame: JsonObject) {
        val response = frame.obj("response")
        response
            ?.obj("usage")
            ?.obj("input_tokens_details")
            ?.int("cached_tokens")
            ?.let { cacheRead = it }
        when (frame.text("type")) {
            "response.output_item.added" -> {
                val item = frame.obj("item")
                val id = item?.text("id")
                val name = item?.text("name")
                if (id != null && name != null) named(id, name)
            }

            "error" -> {
                failure = VendorErrors.responses(frame.text("code"), frame.text("message").orEmpty())
            }

            "response.failed" -> {
                val error = response?.obj("error")
                failure = VendorErrors.responses(error?.text("code"), error?.text("message").orEmpty())
            }
        }
    }
}

internal class ChatTap : Tap() {
    override fun read(frame: JsonObject) {
        frame
            .obj("usage")
            ?.obj("prompt_tokens_details")
            ?.int("cached_tokens")
            ?.let { cacheRead = it }
        frame["error"]?.let { failure = VendorErrors.chat(it) }
    }
}

private fun JsonObject.obj(key: String): JsonObject? = get(key) as? JsonObject

private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.int(key: String): Int? = (get(key) as? JsonPrimitive)?.intOrNull
