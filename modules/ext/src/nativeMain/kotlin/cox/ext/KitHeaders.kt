package cox.ext

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonUnquotedLiteral
import yamlaot.Yaml
import yamlaot.YamlAotException
import yamlaot.YamlValue

/**
 * Front matter YAML read by the kit's `yaml-aot` under the YAML 1.2 core schema: `yes` and `on` stay text, so
 * `disabled: yes` is refused instead of read as true. A float keeps its source text (`1.0`, `.inf`).
 */
public object KitHeaders : HeaderReader {
    override fun read(yaml: String): JsonObject {
        val value =
            try {
                Yaml.parse(yaml)
            } catch (e: YamlAotException) {
                throw ExtException("frontmatter: ${oneLine(e.message)}", e)
            } catch (e: IllegalArgumentException) {
                throw ExtException("frontmatter: ${oneLine(e.message)}", e)
            }
        return when (value) {
            is YamlValue.Map -> json(value) as JsonObject
            YamlValue.Null -> JsonObject(emptyMap())
            else -> throw ExtException("frontmatter: expected a mapping")
        }
    }

    // A notice is one line, so a reader message that spans several is joined.
    private fun oneLine(message: String?): String =
        message
            .orEmpty()
            .lines()
            .joinToString(" ") { it.trim() }
            .trim()

    @OptIn(ExperimentalSerializationApi::class)
    private fun json(value: YamlValue): JsonElement =
        when (value) {
            YamlValue.Null -> JsonNull
            is YamlValue.Bool -> JsonPrimitive(value.value)
            is YamlValue.Int -> JsonPrimitive(value.value)
            is YamlValue.Float -> JsonUnquotedLiteral(value.text)
            is YamlValue.Str -> JsonPrimitive(value.value)
            is YamlValue.Seq -> JsonArray(value.items.map(::json))
            is YamlValue.Map -> JsonObject(value.entries.mapValues { json(it.value) })
        }
}
