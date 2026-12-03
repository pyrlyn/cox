package cox.provider.openai

import cox.protocol.CoxJson
import cox.protocol.ProviderError
import cox.protocol.ProviderException
import cox.protocol.Usage
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

// Reading the vendor's JSON by hand: both wires only ever look at a handful of fields, and a field of the wrong
// type reads as absent, which is what each caller decides to ignore or reject.

/** One SSE payload as JSON; anything else is [ProviderError.Parse] at that frame's ordinal. */
internal fun parseFrame(
    data: String,
    frame: Long,
): JsonElement =
    try {
        CoxJson.parseToJsonElement(data)
    } catch (_: SerializationException) {
        throw ProviderException(ProviderError.Parse(frame))
    }

internal fun JsonElement?.obj(): JsonObject? = this as? JsonObject

/** The field as a string; a number, `null` or anything else is absent. */
internal fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

/** The field as an unsigned integer; a string, a negative or a fraction is absent. */
internal fun JsonObject.count(key: String): Long? =
    (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it >= 0 }

/** Token counts are `Int` in [Usage]; a vendor number beyond that saturates instead of wrapping. */
internal fun Long.tokens(): Int = coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

/** The counters before a stream reported any. */
internal val NO_USAGE: Usage =
    Usage(
        inputTokens = 0,
        outputTokens = 0,
        cacheReadTokens = 0,
        cacheWriteTokens = 0,
        estimated = false,
        costUsd = 0.0,
        latencyMs = 0,
    )
