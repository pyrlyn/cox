package cox.tools

import cox.protocol.ToolError
import cox.protocol.ToolException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// Input helpers shared by the tools. Every malformed input is the same `Denied` shape, so the model reads one
// phrasing instead of several slightly different ones.

/** The member [name] of this input when it is an object that has one. */
internal fun JsonElement.field(name: String): JsonElement? = (this as? JsonObject)?.get(name)

/** The member [name] when it is a JSON string; a number, `null` or a missing member is `null`. */
internal fun JsonElement.stringOrNull(name: String): String? =
    (field(name) as? JsonPrimitive)?.takeIf { it.isString }?.content

/** The string member [name], or a `Denied` failure that names it. */
internal fun JsonElement.strField(name: String): String =
    stringOrNull(name) ?: throw denied("missing or non-string \"$name\" field")

/** A failure the model should read: `Denied` is the variant with room for a message. */
internal fun denied(why: String): ToolException = ToolException(ToolError.Denied(why))
