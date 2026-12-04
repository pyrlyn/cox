package cox.provider.openai

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

/** A `function_call` output item: the start of one tool call. */
internal data class FunctionCallItem(
    val name: String,
    val callId: String,
)

/** `response.function_call_arguments.done`. */
internal data class ArgumentsDone(
    val name: String?,
    val arguments: String,
)

/** `response.usage`, as far as cox reads it. */
internal data class ResponsesUsage(
    val input: Long,
    val output: Long,
    val cached: Long,
)

/** An `error` frame. */
internal data class ResponsesError(
    val code: String?,
    val message: String,
)

/**
 * The shapes of the Responses stream events cox reads. Each one reads `null` when a field the event always carries
 * is missing or has the wrong type, so a known event in an unexpected shape is caught instead of half-read; fields
 * it does not name are ignored, so a field the vendor adds later breaks nothing.
 */
internal object ResponsesWire {
    private const val SEQUENCE = "sequence_number"
    private const val ITEM_ID = "item_id"
    private const val OUTPUT_INDEX = "output_index"

    /** `response.output_text.delta`: the text. */
    fun textDelta(frame: JsonElement): String? =
        streamed(frame)?.takeIf { it.count("content_index") != null }?.string("delta")

    /** `response.function_call_arguments.delta`: the arguments chunk. */
    fun argumentsDelta(frame: JsonElement): String? = streamed(frame)?.string("delta")

    fun argumentsDone(frame: JsonElement): ArgumentsDone? =
        streamed(frame)?.takeIf { optionalString(it, "name") }?.let { event ->
            event.string("arguments")?.let { ArgumentsDone(event.string("name"), it) }
        }

    /** The item of `response.output_item.added` when it opens a function call; `null` for every other item. */
    fun functionCall(item: JsonElement): FunctionCallItem? {
        val call = item.obj()?.takeIf { it.string("type") == "function_call" && it.string("arguments") != null }
        val name = call?.string("name")
        val callId = call?.string("call_id")
        return if (name == null || callId == null) null else FunctionCallItem(name, callId)
    }

    /** `response.usage`; every counter is present together, so a partial object is no usage at all. */
    fun usage(usage: JsonElement?): ResponsesUsage? =
        usage.obj()?.takeIf { complete(it) }?.let { all ->
            ResponsesUsage(
                input = all.count("input_tokens") ?: 0,
                output = all.count("output_tokens") ?: 0,
                cached = all["input_tokens_details"].obj()?.count("cached_tokens") ?: 0,
            )
        }

    fun error(frame: JsonElement): ResponsesError? =
        frame.obj()?.takeIf { it.count(SEQUENCE) != null && optionalString(it, "code") }?.let { event ->
            event.string("message")?.let { ResponsesError(event.string("code"), it) }
        }

    private fun complete(usage: JsonObject): Boolean =
        usage.count("input_tokens") != null &&
            usage.count("output_tokens") != null &&
            usage.count("total_tokens") != null &&
            usage["input_tokens_details"].obj()?.count("cached_tokens") != null &&
            usage["output_tokens_details"].obj()?.count("reasoning_tokens") != null

    // The fields every event about one output item carries.
    private fun streamed(frame: JsonElement): JsonObject? =
        frame.obj()?.takeIf {
            it.count(SEQUENCE) != null && it.string(ITEM_ID) != null && it.count(OUTPUT_INDEX) != null
        }

    private fun optionalString(
        event: JsonObject,
        key: String,
    ): Boolean = event[key].let { it == null || it == JsonNull || event.string(key) != null }
}
