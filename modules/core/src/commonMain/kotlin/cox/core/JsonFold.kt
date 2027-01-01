package cox.core

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * A JSON value as one line per object. A dump on a single line has no lines the cut could keep, so the objects of the
 * root array, and below them those of `children`, become lines; a value or a set of fields that repeats is written
 * once and named where it stood. No value is dropped, and a string that could be read as a number, a literal or one of
 * those names is quoted.
 */
internal object JsonFold {
    // The archive's parser stopped here too. What a command prints must not decide how deep the stack goes.
    private const val MAX_DEPTH = 128

    @OptIn(ExperimentalSerializationApi::class)
    private val parser = Json { maxNestingDepth = MAX_DEPTH }

    /** The lines of [text], or null when it is no JSON array or object, is a table, or would not get shorter. */
    fun lines(text: String): List<String>? {
        val root = parsed(text)?.takeUnless { it is JsonPrimitive || isTable(it) } ?: return null
        val lines = JsonLines(root).all()
        return lines.takeIf { utf8Bytes(it.joinToString("\n")) < utf8Bytes(root.toString()) }
    }

    private fun parsed(text: String): JsonElement? =
        try {
            text.takeIf(::opensValue)?.let(parser::parseToJsonElement)?.takeIf(::isStrict)
        } catch (_: SerializationException) {
            null
        }

    // Nearly all output is no JSON; this spares it the parser.
    private fun opensValue(text: String): Boolean = text.trimStart().firstOrNull()?.let { it in "[{" } == true

    // The parser takes a bare word for a value, so `[INFO]` in a log would pass for an array.
    private fun isStrict(element: JsonElement): Boolean =
        when (element) {
            is JsonObject -> element.values.all(::isStrict)
            is JsonArray -> element.all(::isStrict)
            is JsonPrimitive -> element.isString || element.content in LITERALS || NUMBER.matches(element.content)
        }

    private val NUMBER = Regex("-?(0|[1-9][0-9]*)([.][0-9]+)?([eE][+-]?[0-9]+)?")
}

private val LITERALS = setOf("null", "true", "false")
private val PLAIN = Regex("[A-Za-z_./][A-Za-z0-9_./:@%+-]*")
private val REFERENCES = Regex("[ve][0-9]+")
private const val MIN_TABLE_COLUMNS = 3

private const val TYPE = "type"
private const val NAME = "name"
private const val ID = "id"
private const val CHILDREN = "children"
private const val NO_TYPE = "OBJ"

/** Objects with the same three or more scalar fields: a name for a row would be longer than what it saves. */
private fun isTable(element: JsonElement): Boolean {
    val rows = element as? JsonArray ?: return false
    val columns = (rows.firstOrNull() as? JsonObject)?.keys.orEmpty()
    return rows.size > 1 &&
        columns.size >= MIN_TABLE_COLUMNS &&
        rows.all { row -> row is JsonObject && row.keys == columns && row.values.all { it is JsonPrimitive } }
}

private fun quoted(text: String): String = JsonPrimitive(text).toString()

private fun isPlain(text: String): Boolean = PLAIN.matches(text) && text !in LITERALS && !REFERENCES.matches(text)

private fun token(text: String): String = if (isPlain(text)) text else quoted(text)

private fun JsonObject.scalar(key: String): JsonPrimitive? = this[key] as? JsonPrimitive

private fun JsonObject.children(): List<JsonElement> = (this[CHILDREN] as? JsonArray).orEmpty()

// A type that is not a plain word stays a field.
private fun JsonObject.label(): String? =
    scalar(TYPE)?.takeIf { it.isString }?.content?.takeIf { isPlain(it) && it != NO_TYPE }

/** What is left of a node beside its type, name and id, which have a place of their own, and the lines below it. */
private fun JsonObject.fields(): JsonObject =
    JsonObject(
        filterNot { (key, _) ->
            when (key) {
                TYPE -> label() != null
                NAME, ID -> scalar(key) != null
                CHILDREN -> children().isNotEmpty()
                else -> false
            }
        },
    )

/** The arrays and objects that stand in more than one place, whatever order their keys have there. */
private class SharedValues {
    private val uses = HashMap<JsonElement, Int>()

    // Named in the order of their first use, so the same value always folds to the same text.
    private val names = LinkedHashMap<JsonElement, String>()

    fun lines(): List<String> = names.map { (value, name) -> "$name $value" }

    fun count(value: JsonElement) {
        if (value is JsonPrimitive || isTable(value)) return
        uses[value] = (uses[value] ?: 0) + 1
        when (value) {
            is JsonObject -> value.values.forEach(::count)
            is JsonArray -> value.forEach(::count)
        }
    }

    /** [value] as it stands in a line: a plain word needs no quotes there. */
    fun inline(value: JsonElement): String =
        if (value is JsonPrimitive && value.isString) token(value.content) else json(value)

    private fun json(value: JsonElement): String =
        named(value) ?: when (value) {
            is JsonPrimitive -> value.toString()
            is JsonArray -> value.joinToString(",", "[", "]", transform = ::json)
            is JsonObject -> value.entries.joinToString(",", "{", "}") { (key, held) -> "${quoted(key)}:${json(held)}" }
        }

    private fun named(value: JsonElement): String? {
        val repeats = value !is JsonPrimitive && (uses[value] ?: 0) > 1 && value.toString().length > MIN_LENGTH
        return if (repeats) names.getOrPut(value) { "v${names.size + 1}" } else null
    }

    private companion object {
        // A shorter value costs about as much as its name.
        const val MIN_LENGTH = 8
    }
}

/** Folds [root] into lines. */
private class JsonLines(
    private val root: JsonElement,
) {
    private class Element(
        val name: String,
        val text: String,
    )

    private val shared = SharedValues()
    private val uses = HashMap<JsonObject, Int>()
    private val elements = LinkedHashMap<JsonObject, Element>()

    fun all(): List<String> {
        val nodes = root as? JsonArray ?: listOf(root)
        nodes.forEach(::count)
        val lines = nodes.flatMap { render(it, indent = "") }
        return section("VARS", shared.lines()) + section("ELEMENTS", elements.values.map { it.name + it.text }) + lines
    }

    private fun section(
        title: String,
        lines: List<String>,
    ): List<String> = if (lines.isEmpty()) lines else listOf(title) + lines

    /** Counts what [node] holds. The node itself is not counted: each one keeps its line. */
    private fun count(node: JsonElement) {
        if (node !is JsonObject) return shared.count(node)
        val fields = node.fields()
        uses[fields] = (uses[fields] ?: 0) + 1
        fields.values.forEach(shared::count)
        node.children().forEach(::count)
    }

    private fun render(
        node: JsonElement,
        indent: String,
    ): List<String> {
        if (node !is JsonObject) return listOf(indent + shared.inline(node))
        val name = node.scalar(NAME)?.let { " $it" }.orEmpty()
        val id = node.scalar(ID)?.let { " #${shared.inline(it)}" }.orEmpty()
        val line = "$indent[${node.label() ?: NO_TYPE}]$name$id${body(node.fields())}"
        return listOf(line) + node.children().flatMap { render(it, indent + INDENT) }
    }

    /** The fields of one line, or the name of their set when writing it each time costs more. */
    private fun body(fields: JsonObject): String =
        elements[fields]?.let { REFERENCE + it.name } ?: written(fields, uses[fields] ?: 0)

    private fun written(
        fields: JsonObject,
        uses: Int,
    ): String {
        val text = fields.entries.joinToString("") { (key, value) -> " ${token(key)}=${shared.inline(value)}" }
        if ((uses - 1) * text.length <= uses * REFERENCE_COST) return text
        val name = "e${elements.size + 1}"
        elements[fields] = Element(name, text)
        return REFERENCE + name
    }

    private companion object {
        const val INDENT = "  "
        const val REFERENCE = " template="

        // A reference with a two-digit name.
        const val REFERENCE_COST = REFERENCE.length + 3
    }
}
