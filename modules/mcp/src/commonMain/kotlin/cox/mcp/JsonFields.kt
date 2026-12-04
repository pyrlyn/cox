package cox.mcp

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

// Reads of one member of a peer's JSON. A member of the wrong type reads as absent: what a peer sends is untrusted,
// and a malformed member must not end the session.

/** The string member [key], or `null`. */
internal fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

/** The boolean member [key], or `null`. */
internal fun JsonObject.flag(key: String): Boolean? =
    (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull

/** The object member [key], or `null`. */
internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
