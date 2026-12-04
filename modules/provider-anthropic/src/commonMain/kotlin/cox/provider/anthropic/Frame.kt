package cox.provider.anthropic

import cox.protocol.CoxJson
import cox.protocol.ProviderError
import cox.protocol.ProviderException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Reads the fields of one SSE frame body by hand. Only what the stream acts on is checked: an object cox dispatches
 * on must be there, a field it reads must have the right type when present, and everything else, unknown fields
 * included, is left alone so an additive API change never fails a call. A frame that breaks a rule is
 * [ProviderError.Parse] at [line], the frame's ordinal in the stream.
 */
internal class Frame(
    private val line: Long,
) {
    /** The parsed body; text that is not JSON at all fails here. */
    fun parse(data: String): JsonElement =
        try {
            CoxJson.parseToJsonElement(data)
        } catch (_: SerializationException) {
            fail()
        }

    /** The object under [key], which must be there. */
    fun required(
        parent: JsonElement,
        key: String,
    ): JsonObject = (parent as? JsonObject)?.get(key) as? JsonObject ?: fail()

    /** The object under [key], or `null` when it is absent or `null`. */
    fun optional(
        parent: JsonObject,
        key: String,
    ): JsonObject? =
        when (val value = parent[key]) {
            null, JsonNull -> null
            is JsonObject -> value
            else -> fail()
        }

    /** The string under [key], or `null` when it is absent or `null`. */
    fun string(
        parent: JsonObject,
        key: String,
    ): String? =
        when (val value = parent[key]) {
            null, JsonNull -> null
            is JsonPrimitive -> if (value.isString) value.content else fail()
            else -> fail()
        }

    /**
     * The token counter under [key], or `null` when it is absent or `null`. The ledger counts in [Int], so a count
     * past that saturates instead of wrapping to a small, cheap-looking number. A negative count fails the frame,
     * except where the API types the field as [signed]: there it is no count.
     */
    fun count(
        parent: JsonObject,
        key: String,
        signed: Boolean = false,
    ): Int? {
        val value = parent[key]
        val text = (value as? JsonPrimitive)?.takeUnless { it.isString || it is JsonNull }?.content
        val number = text?.let { it.toLongOrNull() ?: Long.MAX_VALUE.takeIf { _ -> DIGITS.matches(it) } }
        return when {
            value == null || value == JsonNull -> null
            number == null -> fail()
            number < 0 -> if (signed) null else fail()
            else -> number.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        }
    }

    fun fail(): Nothing = throw ProviderException(ProviderError.Parse(line))

    private companion object {
        val DIGITS = Regex("[0-9]+")
    }
}
