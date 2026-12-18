package cox.config

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

/**
 * The archive's config schema (`docs/config.jsonschema`, generated there from the config types) read as the
 * check every layer passes: unknown keys, wrong types, unknown enum values and out-of-range numbers fail with the
 * dotted key. Only the keywords that file uses are understood: `$ref`, `type`, `properties`,
 * `additionalProperties`, `items`, `oneOf` with `const`, `minimum`, `maximum` and the integer `format`s.
 */
internal class Schema private constructor(
    private val root: JsonObject,
) {
    private val defs: JsonObject = root[DEFS]?.jsonObject ?: JsonObject(emptyMap())

    /** The defaults the schema gives every key, as one tree: what the archive's types filled in when unset. */
    fun defaults(): JsonObject = defaultsOf(root)

    /** Throws [ConfigException] at the first key of [tree] the schema refuses. */
    fun check(tree: JsonObject) {
        problem(root, tree, "")?.let { throw ConfigException(it.first, it.second) }
    }

    private fun resolve(schema: JsonObject): JsonObject {
        val ref = (schema[REF] as? JsonPrimitive)?.content ?: return schema
        return resolve(defs[ref.removePrefix(REF_PREFIX)]?.jsonObject ?: error("schema has no $ref"))
    }

    private fun defaultsOf(schema: JsonObject): JsonObject {
        val properties = resolve(schema)[PROPERTIES] as? JsonObject ?: return JsonObject(emptyMap())
        return JsonObject(
            properties.mapValues { (_, property) ->
                val own = property.jsonObject[DEFAULT]
                val nested = defaultsOf(property.jsonObject)
                if (own is JsonObject) merge(nested, own) else own ?: nested
            },
        )
    }

    // A refusal is the dotted key and the reason, the shape of `CoreError.Config`.
    private fun problem(
        schema: JsonObject,
        value: JsonElement,
        key: String,
    ): Pair<String, String>? {
        val resolved = resolve(schema)
        val choices = resolved[ONE_OF] as? JsonArray
        val constant = resolved[CONST]
        return when {
            choices != null -> oneOf(choices, value, key)
            !typeMatches(resolved, value) -> key to "invalid type: ${kind(value)}, expected ${expected(resolved)}"
            constant != null && constant != value -> key to "expected `${(constant as JsonPrimitive).content}`"
            value is JsonObject -> objectProblem(resolved, value, key)
            value is JsonArray -> itemsProblem(resolved, value, key)
            else -> rangeProblem(resolved, value, key)
        }
    }

    private fun oneOf(
        choices: JsonArray,
        value: JsonElement,
        key: String,
    ): Pair<String, String>? {
        if (choices.any { problem(it.jsonObject, value, key) == null }) return null
        val names = choices.mapNotNull { (it.jsonObject[CONST] as? JsonPrimitive)?.content }
        val shown = (value as? JsonPrimitive)?.content ?: kind(value)
        return key to "unknown variant `$shown`, expected one of ${names.joinToString(", ") { "`$it`" }}"
    }

    private fun objectProblem(
        schema: JsonObject,
        value: JsonObject,
        key: String,
    ): Pair<String, String>? {
        val properties = schema[PROPERTIES] as? JsonObject ?: JsonObject(emptyMap())
        val extra = schema[ADDITIONAL]
        return value.entries.firstNotNullOfOrNull { (name, child) ->
            val path = if (key.isEmpty()) name else "$key.$name"
            val own = properties[name]?.jsonObject
            when {
                own != null -> problem(own, child, path)
                extra is JsonObject -> problem(extra, child, path)
                extra is JsonPrimitive && extra.booleanOrNull == false -> path to "unknown field `$name`"
                else -> null
            }
        }
    }

    private fun itemsProblem(
        schema: JsonObject,
        value: JsonArray,
        key: String,
    ): Pair<String, String>? {
        val items = schema[ITEMS] as? JsonObject ?: return null
        return value.firstNotNullOfOrNull { problem(items, it, key) }
    }

    private fun rangeProblem(
        schema: JsonObject,
        value: JsonElement,
        key: String,
    ): Pair<String, String>? {
        val number = (value as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull ?: return null
        val format = (schema[FORMAT] as? JsonPrimitive)?.content
        val low = (schema[MINIMUM] as? JsonPrimitive)?.doubleOrNull ?: UNSIGNED_MIN.takeIf { format in UNSIGNED }
        val high = (schema[MAXIMUM] as? JsonPrimitive)?.doubleOrNull ?: UINT32_MAX.takeIf { format == UINT32 }
        val inside = (low == null || number >= low) && (high == null || number <= high)
        return when {
            !number.isFinite() -> key to "${value.content} must be a finite number"
            inside -> null
            else -> key to "${value.content} is out of range ${bound(low)}..=${bound(high)}"
        }
    }

    private fun typeMatches(
        schema: JsonObject,
        value: JsonElement,
    ): Boolean {
        val types =
            when (val type = schema[TYPE]) {
                is JsonPrimitive -> listOf(type.content)
                is JsonArray -> type.map { (it as JsonPrimitive).content }
                else -> return true
            }
        return types.any { it == kindName(value) || (it == NUMBER && kindName(value) == INTEGER) }
    }

    companion object {
        private const val DEFS = "\$defs"
        private const val REF = "\$ref"
        private const val REF_PREFIX = "#/\$defs/"
        private const val TYPE = "type"
        private const val PROPERTIES = "properties"
        private const val ADDITIONAL = "additionalProperties"
        private const val ITEMS = "items"
        private const val ONE_OF = "oneOf"
        private const val CONST = "const"
        private const val DEFAULT = "default"
        private const val MINIMUM = "minimum"
        private const val MAXIMUM = "maximum"
        private const val FORMAT = "format"
        private const val NUMBER = "number"
        private const val INTEGER = "integer"
        private const val UINT32 = "uint32"
        private val UNSIGNED = setOf(UINT32, "uint64", "uint16", "uint8")
        private const val UNSIGNED_MIN = 0.0
        private const val UINT32_MAX = 4_294_967_295.0

        /** The schema cox ships, the archive's own. */
        val shipped: Schema by lazy {
            Schema(Json.parseToJsonElement(ConfigSchemaData.files.getValue("config.jsonschema")).jsonObject)
        }

        private fun expected(schema: JsonObject): String =
            when (val type = schema[TYPE]) {
                is JsonArray -> type.joinToString(" or ") { (it as JsonPrimitive).content }
                else -> (schema[FORMAT] as? JsonPrimitive)?.content ?: (type as JsonPrimitive).content
            }

        private fun bound(value: Double?): String =
            when {
                value == null -> ""
                value == kotlin.math.floor(value) -> value.toLong().toString()
                else -> value.toString()
            }

        /** The JSON Schema type name of [value]; TOML keeps integers and floats apart, so this does too. */
        fun kindName(value: JsonElement): String =
            when (value) {
                is JsonObject -> "object"
                is JsonArray -> "array"
                JsonNull -> "null"
                is JsonPrimitive -> primitiveKind(value)
            }

        private fun primitiveKind(value: JsonPrimitive): String =
            when {
                value.isString -> "string"
                value.booleanOrNull != null -> "boolean"
                isInteger(value) -> INTEGER
                else -> NUMBER
            }

        fun isInteger(value: JsonPrimitive): Boolean =
            !value.isString && value.longOrNull != null && value.content.none { it == '.' || it == 'e' || it == 'E' }

        private fun kind(value: JsonElement): String =
            when (value) {
                is JsonPrimitive if value.isString -> "string \"${value.content}\""
                is JsonPrimitive if value !is JsonNull -> "${kindName(value)} `${value.content}`"
                else -> kindName(value)
            }
    }
}
