package cox.cli

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

/**
 * The part of JSON Schema a structured answer is held to: types, `enum` and `const`, objects, arrays, string and
 * number bounds, `pattern`, the combinators and local `$ref`s, in draft-07 and 2020-12 spelling. [keywordsIn]
 * names every keyword a schema uses that is checked nowhere, so the caller can refuse it instead of passing an
 * answer the schema would have failed.
 */
internal class SchemaCheck(
    private val root: JsonElement,
) {
    /** What is wrong with [value], one line each, `<JSON pointer>: <reason>`; empty when it matches. */
    fun errors(value: JsonElement): List<String> = mutableListOf<String>().also { check(root, value, "", it) }

    fun check(
        schema: JsonElement,
        value: JsonElement,
        at: String,
        out: MutableList<String>,
    ) {
        when (schema) {
            is JsonObject -> {
                checkObject(schema, value, at, out)
            }

            // `true` takes anything and `false` nothing; any other value is no schema and was refused on parse.
            else -> {
                if ((schema as? JsonPrimitive)?.booleanOrNull ==
                    false
                ) {
                    out += "${shown(at)}: nothing is allowed here"
                }
            }
        }
    }

    private fun checkObject(
        schema: JsonObject,
        value: JsonElement,
        at: String,
        out: MutableList<String>,
    ) {
        schema[REF]?.let { check(resolve(it), value, at, out) }
        typeError(schema, value)?.let { out += "${shown(at)}: $it" }
        valueError(schema, value)?.let { out += "${shown(at)}: $it" }
        combinators(schema, value, at, out)
        when (value) {
            is JsonObject -> objectErrors(this, schema, value, at, out)
            is JsonArray -> arrayErrors(this, schema, value, at, out)
            is JsonPrimitive -> scalarErrors(schema, value)?.let { out += "${shown(at)}: $it" }
        }
    }

    private fun combinators(
        schema: JsonObject,
        value: JsonElement,
        at: String,
        out: MutableList<String>,
    ) {
        (schema[ALL_OF] as? JsonArray)?.forEach { check(it, value, at, out) }
        (schema[ANY_OF] as? JsonArray)?.let { options ->
            if (options.none { matches(it, value) }) out += "${shown(at)}: matches none of the `anyOf` schemas"
        }
        (schema[ONE_OF] as? JsonArray)?.let { options ->
            val count = options.count { matches(it, value) }
            if (count != 1) out += "${shown(at)}: matches $count of the `oneOf` schemas, not exactly one"
        }
        schema[NOT]?.let { if (matches(it, value)) out += "${shown(at)}: matches the `not` schema" }
    }

    private fun matches(
        schema: JsonElement,
        value: JsonElement,
    ): Boolean = mutableListOf<String>().also { check(schema, value, "", it) }.isEmpty()

    // Only a pointer into this document: `#/$defs/name` or `#/definitions/name`, and `#` for the root.
    private fun resolve(ref: JsonElement): JsonElement {
        val pointer = (ref as? JsonPrimitive)?.content.orEmpty()
        return pointer
            .removePrefix("#")
            .split('/')
            .filter { it.isNotEmpty() }
            .fold(root as JsonElement?) { node, part -> (node as? JsonObject)?.get(unescape(part)) }
            ?: throw RunRefused("--json-schema: `\$ref` $pointer points at nothing in the schema")
    }

    companion object {
        private const val REF = "\$ref"
        private const val ALL_OF = "allOf"
        private const val ANY_OF = "anyOf"
        private const val ONE_OF = "oneOf"
        private const val NOT = "not"

        /** Every keyword the check reads; a word beside these that is no annotation is refused on parse. */
        val CHECKED: Set<String> =
            setOf(REF, ALL_OF, ANY_OF, ONE_OF, NOT, "type", "enum", "const") + OBJECT_KEYWORDS + ARRAY_KEYWORDS +
                SCALAR_KEYWORDS

        /** Words that describe and change nothing a check could fail. */
        val ANNOTATIONS: Set<String> =
            setOf(
                "\$schema",
                "\$id",
                "\$comment",
                "\$defs",
                "definitions",
                "title",
                "description",
                "default",
                "examples",
                "format",
                "deprecated",
                "readOnly",
                "writeOnly",
            )

        /** The JSON pointer [at], with `/` for the root. */
        fun shown(at: String): String = at.ifEmpty { "/" }

        private fun unescape(part: String): String = part.replace("~1", "/").replace("~0", "~")
    }
}

/** Every keyword [schema] uses, in every subschema, that [SchemaCheck] neither checks nor reads as an annotation. */
internal fun keywordsIn(schema: JsonElement): Set<String> =
    when (schema) {
        is JsonObject -> {
            schema
                .flatMap { (key, value) ->
                    val own =
                        if (key in SchemaCheck.CHECKED ||
                            key in SchemaCheck.ANNOTATIONS
                        ) {
                            emptySet()
                        } else {
                            setOf(key)
                        }
                    // Property names are data, not keywords: only their schemas are walked.
                    val below =
                        if (key == "properties" || key == "\$defs" || key == "definitions") {
                            (value as? JsonObject)?.values?.flatMap(::keywordsIn).orEmpty()
                        } else {
                            keywordsIn(value)
                        }
                    own + below
                }.toSet()
        }

        is JsonArray -> {
            schema.flatMap(::keywordsIn).toSet()
        }

        else -> {
            emptySet()
        }
    }

private fun typeError(
    schema: JsonObject,
    value: JsonElement,
): String? {
    val wanted =
        when (val type = schema["type"]) {
            is JsonPrimitive -> listOf(type.content)
            is JsonArray -> type.map { (it as? JsonPrimitive)?.content.orEmpty() }
            else -> return null
        }
    val kinds = kindsOf(value)
    return if (wanted.any { it in kinds }) null else "expected ${wanted.joinToString(" or ")}, got ${kinds.first()}"
}

private fun valueError(
    schema: JsonObject,
    value: JsonElement,
): String? {
    val allowed = schema["enum"] as? JsonArray
    val const = schema["const"]
    return when {
        allowed != null && allowed.none { sameValue(it, value) } -> "$value is not one of $allowed"
        const != null && !sameValue(const, value) -> "$value is not $const"
        else -> null
    }
}

/** The JSON Schema types [value] is: the first is its own, and a whole number is an `integer` too. */
internal fun kindsOf(value: JsonElement): List<String> =
    when (value) {
        is JsonObject -> listOf("object")
        is JsonArray -> listOf("array")
        JsonNull -> listOf("null")
        is JsonPrimitive -> primitiveKinds(value)
    }

private fun primitiveKinds(value: JsonPrimitive): List<String> {
    val number = value.doubleOrNull
    return when {
        value.isString -> listOf("string")
        value.booleanOrNull != null -> listOf("boolean")
        number != null && number == kotlin.math.floor(number) -> listOf("integer", "number")
        else -> listOf("number")
    }
}

// JSON Schema compares numbers by value, so 1 and 1.0 are the same; everything else as JSON.
private fun sameValue(
    a: JsonElement,
    b: JsonElement,
): Boolean {
    val x = (a as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
    val y = (b as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
    return if (x != null && y != null) x == y else a == b
}
