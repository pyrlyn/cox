package cox.mcp

import cox.jsonrpc.text
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

// MCP elicitation: the requested schema as the one-question-at-a-time prompts a surface's question modal shows. Pure
// mapping, no I/O, so the client's handler and the tests share it.

/** The string shapes the spec names; checked by hand. */
public enum class Format { EMAIL, URI, DATE, DATE_TIME }

/** One choice of an enum field: the person sees [label], the server gets [value]. */
public data class Option(
    public val value: JsonElement,
    public val label: String,
)

/** What one field accepts. */
public sealed interface Kind {
    public data class Text(
        public val format: Format? = null,
        public val minLen: Int? = null,
        public val maxLen: Int? = null,
    ) : Kind

    public data class Number(
        public val integer: Boolean,
        public val min: Double? = null,
        public val max: Double? = null,
    ) : Kind

    public data object Bool : Kind

    public data class One(
        public val options: List<Option>,
    ) : Kind

    public data class Many(
        public val options: List<Option>,
        public val min: Long? = null,
        public val max: Long? = null,
    ) : Kind
}

/** One property of the requested schema, as one question. */
public data class Field(
    public val key: String,
    public val label: String,
    public val help: String?,
    public val kind: Kind,
    public val required: Boolean,
    public val default: JsonElement?,
)

/** A property whose shape cox cannot ask for; the caller declines rather than send a form the server cannot read. */
public class SchemaException(
    message: String,
) : Exception(message)

/** The schema's fields in its property order, which is the order the server wrote them in. */
public fun fields(schema: JsonObject): List<Field> {
    val required = (schema["required"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }.toSet()
    return (schema["properties"] as? JsonObject).orEmpty().map { (key, def) ->
        val property = def as? JsonObject ?: throw SchemaException("field `$key` has a type cox cannot ask for")
        Field(
            key = key,
            label = property.text("title") ?: key,
            help = property.text("description"),
            kind = kindOf(key, property),
            required = key in required,
            default = property["default"],
        )
    }
}

private fun kindOf(
    key: String,
    def: JsonObject,
): Kind =
    when (def.text("type")) {
        "string" -> stringKind(def)
        "number" -> Kind.Number(integer = false, min = def.number("minimum"), max = def.number("maximum"))
        "integer" -> Kind.Number(integer = true, min = def.number("minimum"), max = def.number("maximum"))
        "boolean" -> Kind.Bool
        "array" -> manyKind(def)
        else -> null
    } ?: throw SchemaException("field `$key` has a type cox cannot ask for")

private fun stringKind(def: JsonObject): Kind? {
    val values = def["enum"] as? JsonArray
    val titled = def["oneOf"] as? JsonArray
    return when {
        // `enumNames` labels `enum` by position: the shape before the 2025-11-25 spec.
        values != null -> Kind.One(plainOptions(values, def["enumNames"] as? JsonArray))

        titled != null -> titledOptions(titled)?.let { Kind.One(it) }

        else -> Kind.Text(formatOf(def.text("format")), def.whole("minLength"), def.whole("maxLength"))
    }
}

private fun manyKind(def: JsonObject): Kind? {
    val items = def["items"] as? JsonObject ?: return null
    val values = items["enum"] as? JsonArray
    val options =
        if (values !=
            null
        ) {
            plainOptions(values, null)
        } else {
            (items["anyOf"] as? JsonArray)?.let(::titledOptions)
        }
    return options?.let { Kind.Many(it, def.number("minItems")?.toLong(), def.number("maxItems")?.toLong()) }
}

private fun plainOptions(
    values: JsonArray,
    names: JsonArray?,
): List<Option> =
    values.mapIndexed { index, value ->
        val text = (value as? JsonPrimitive)?.content.orEmpty()
        Option(JsonPrimitive(text), (names?.getOrNull(index) as? JsonPrimitive)?.content ?: text)
    }

/** `[{ "const": ..., "title": ... }]`; `null` when an entry has no string const and title. */
private fun titledOptions(entries: JsonArray): List<Option>? =
    entries
        .map { entry ->
            val option = entry as? JsonObject
            val value = option?.text("const")
            val title = option?.text("title")
            if (value == null || title == null) return null
            Option(JsonPrimitive(value), title)
        }

/** A format cox does not check is accepted as plain text: the server still validates what it receives. */
private fun formatOf(name: String?): Format? =
    when (name) {
        "email" -> Format.EMAIL
        "uri" -> Format.URI
        "date" -> Format.DATE
        "date-time" -> Format.DATE_TIME
        else -> null
    }

private fun JsonObject.number(key: String): Double? =
    (this[key] as? JsonPrimitive)
        ?.takeIf {
            !it.isString
        }?.doubleOrNull

private fun JsonObject.whole(key: String): Int? =
    (this[key] as? JsonPrimitive)
        ?.takeIf {
            !it.isString
        }?.longOrNull
        ?.toInt()
