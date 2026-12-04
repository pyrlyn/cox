package cox.tools

import cox.protocol.denied
import cox.protocol.field
import cox.protocol.stringOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

// The optional members of the search tools' input. A member that is there with the wrong type is refused rather than
// read as absent, as the archive's typed input was.

/** The string member [name]; `null` when it is missing or JSON `null`. */
internal fun JsonElement.optionalString(name: String): String? =
    when (field(name)) {
        null, JsonNull -> null
        else -> stringOrNull(name) ?: throw denied("non-string \"$name\" field")
    }

/** The non-negative integer member [name]; `null` when it is missing or JSON `null`. A huge count saturates. */
internal fun JsonElement.optionalCount(name: String): Int? =
    when (val value = field(name)) {
        null, JsonNull -> null
        else -> count(value) ?: throw denied("\"$name\" must be a non-negative integer")
    }

private fun count(value: JsonElement): Int? =
    (value as? JsonPrimitive)
        ?.takeUnless { it.isString }
        ?.longOrNull
        ?.takeIf { it >= 0 }
        ?.coerceAtMost(Int.MAX_VALUE.toLong())
        ?.toInt()
