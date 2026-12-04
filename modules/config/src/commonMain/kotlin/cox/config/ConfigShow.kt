package cox.config

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// `cox config show` and `get`: the effective tree as `key = value` lines. The tree carries every key the schema
// knows, so the lines are the same set the archive printed from its serialized config.

/** Every `(dotted.key, value)` leaf of the effective config, sorted by key; arrays are leaves. */
public fun LoadedConfig.leaves(): List<Pair<String, JsonElement>> = tree.leaves().sortedBy { it.first }

/** The lines `cox config show [--sources]` prints, in order; [withSources] adds `  # <layer>` to each. */
public fun LoadedConfig.showLines(withSources: Boolean): List<String> =
    leaves().map { (key, value) ->
        val line = "$key = ${tomlText(value)}"
        if (withSources) "$line  # ${sourceOf(key).label}" else line
    }

/** `cox config get <key>`: the value bare (a string unquoted); `null` when no such key exists. */
public fun LoadedConfig.valueOf(key: String): String? =
    tree.at(dotted(key))?.let { value ->
        if (value is JsonPrimitive && value.isString) value.content else tomlText(value)
    }

/** A leaf the way TOML would write it, strings quoted and escaped as the archive's Rust `{:?}` did. */
internal fun tomlText(value: JsonElement): String =
    when (value) {
        JsonNull -> "\"\""

        is JsonPrimitive -> if (value.isString) debugQuote(value.content) else value.content

        is JsonArray -> value.joinToString(", ", "[", "]") { tomlText(it) }

        // Only a table under a key that is itself a leaf name, which `get` can be asked for.
        is JsonObject -> value.toString()
    }

private const val LAST_CONTROL = 0x1f
private const val DEL = 0x7f
private const val HEX = 16

private fun debugQuote(text: String): String =
    buildString {
        append('"')
        text.forEach { c ->
            when {
                c == '"' -> append("\\\"")
                c == '\\' -> append("\\\\")
                c == '\n' -> append("\\n")
                c == '\r' -> append("\\r")
                c == '\t' -> append("\\t")
                c == '\u0000' -> append("\\0")
                c.code <= LAST_CONTROL || c.code == DEL -> append("\\u{").append(c.code.toString(HEX)).append('}')
                else -> append(c)
            }
        }
        append('"')
    }
