package cox.cli

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

// The keywords of one kind of value; each is read only when the value is of that kind, as JSON Schema says.
internal val OBJECT_KEYWORDS = setOf("properties", "required", "additionalProperties", "minProperties", "maxProperties")
internal val ARRAY_KEYWORDS = setOf("items", "prefixItems", "minItems", "maxItems", "uniqueItems")
internal val SCALAR_KEYWORDS =
    setOf("minLength", "maxLength", "pattern", "minimum", "maximum", "exclusiveMinimum", "exclusiveMaximum")

internal fun objectErrors(
    check: SchemaCheck,
    schema: JsonObject,
    value: JsonObject,
    at: String,
    out: MutableList<String>,
) {
    val properties = schema["properties"] as? JsonObject ?: JsonObject(emptyMap())
    (schema["required"] as? JsonArray)?.forEach { name ->
        val key = (name as? JsonPrimitive)?.content.orEmpty()
        if (key !in value) out += "${SchemaCheck.shown(at)}: missing required property `$key`"
    }
    val additional = schema["additionalProperties"]
    for ((key, item) in value) {
        val below = "$at/${key.replace("~", "~0").replace("/", "~1")}"
        val own = properties[key] ?: additional ?: continue
        check.check(own, item, below, out)
    }
    sizeError(schema, "minProperties", "maxProperties", value.size, "properties")?.let {
        out += "${SchemaCheck.shown(at)}: $it"
    }
}

internal fun arrayErrors(
    check: SchemaCheck,
    schema: JsonObject,
    value: JsonArray,
    at: String,
    out: MutableList<String>,
) {
    // Draft-07 wrote 2020-12's `prefixItems` as an array under `items`.
    val prefix =
        (schema["prefixItems"] ?: schema["items"]?.takeIf { it is JsonArray }) as? JsonArray ?: JsonArray(emptyList())
    val items = schema["items"]
    value.forEachIndexed { index, item ->
        val own = prefix.getOrNull(index) ?: items?.takeIf { it !is JsonArray }
        own?.let { check.check(it, item, "$at/$index", out) }
    }
    sizeError(schema, "minItems", "maxItems", value.size, "items")?.let { out += "${SchemaCheck.shown(at)}: $it" }
    val unique = (schema["uniqueItems"] as? JsonPrimitive)?.content == "true"
    if (unique && value.toSet().size != value.size) out += "${SchemaCheck.shown(at)}: items are not unique"
}

/** What a string or number breaks of [schema]'s bounds and pattern. */
internal fun scalarErrors(
    schema: JsonObject,
    value: JsonPrimitive,
): String? =
    if (value.isString) {
        stringError(schema, value.content)
    } else {
        value.doubleOrNull?.let { numberError(schema, it) }
    }

private fun stringError(
    schema: JsonObject,
    text: String,
): String? {
    // JSON Schema counts characters, so a character outside the BMP is one, not the two halves Kotlin counts.
    val length = text.codePointCount()
    val pattern = (schema["pattern"] as? JsonPrimitive)?.content
    return sizeError(schema, "minLength", "maxLength", length, "characters")
        ?: pattern?.takeIf { !Regex(it).containsMatchIn(text) }?.let { "does not match the pattern `$it`" }
}

private fun numberError(
    schema: JsonObject,
    number: Double,
): String? {
    fun bound(key: String): Double? = (schema[key] as? JsonPrimitive)?.doubleOrNull
    val low = bound("minimum")
    val high = bound("maximum")
    val above = bound("exclusiveMinimum")
    val below = bound("exclusiveMaximum")
    return when {
        low != null && number < low -> "$number is below the minimum $low"
        high != null && number > high -> "$number is above the maximum $high"
        above != null && number <= above -> "$number is not above $above"
        below != null && number >= below -> "$number is not below $below"
        else -> null
    }
}

private fun sizeError(
    schema: JsonObject,
    minKey: String,
    maxKey: String,
    size: Int,
    what: String,
): String? {
    val min = (schema[minKey] as? JsonPrimitive)?.intOrNull
    val max = (schema[maxKey] as? JsonPrimitive)?.intOrNull
    return when {
        min != null && size < min -> "has $size $what, fewer than $min"
        max != null && size > max -> "has $size $what, more than $max"
        else -> null
    }
}

private fun String.codePointCount(): Int = length - count { it.isLowSurrogate() }
