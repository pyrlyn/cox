package cox.ext

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Why an extension file was skipped. The message is one line: it becomes a notice as it is. */
public open class ExtException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/** The file has no `---` header at all, which a command or a style may lack and a skill or an agent may not. */
public class NoFrontMatter : ExtException("no frontmatter block (expected `---` on the first line)")

/**
 * Reads the YAML between the `---` lines into a JSON tree: a mapping, or an empty one for an empty header. The
 * platform supplies it; a header that does not parse, or is not a mapping, throws [ExtException].
 */
public fun interface HeaderReader {
    /** [yaml] as its mapping. */
    public fun read(yaml: String): JsonObject
}

/**
 * The YAML front matter (`---` … `---`) skills, commands, agent definitions, path rules and output styles share. One
 * place splits and reads it, so every extension file fails the same way: a malformed header is an [ExtException]
 * the caller turns into a notice, never a crash and never a silently empty definition.
 */
public object FrontMatter {
    private const val FENCE = "---"
    private const val CRLF_FENCE = "$FENCE\r\n"
    private const val LF_FENCE = "$FENCE\n"

    /** [text] split into its YAML header and the body after the closing `---`. */
    public fun split(text: String): Pair<String, String> {
        val rest =
            when {
                text.startsWith(CRLF_FENCE) -> text.substring(CRLF_FENCE.length)
                text.startsWith(LF_FENCE) -> text.substring(LF_FENCE.length)
                else -> throw NoFrontMatter()
            }
        var offset = 0
        while (offset < rest.length) {
            val newline = rest.indexOf('\n', offset)
            val end = if (newline < 0) rest.length else newline + 1
            if (rest.substring(offset, end).trimEnd('\r', '\n') == FENCE) {
                return rest.substring(0, offset) to rest.substring(end)
            }
            offset = end
        }
        throw ExtException("unterminated frontmatter (no closing `---`)")
    }

    /** The header of [text], read by [reader], and the body after it. */
    public fun parse(
        text: String,
        reader: HeaderReader,
    ): Pair<Header, String> {
        val (yaml, body) = split(text)
        return Header(reader.read(yaml)) to body
    }

    /**
     * A free-form field as text: a string as it is, anything else as YAML would write it. The YAML reader keeps a
     * number's source text, so `1.0` stays `1.0` and `.inf` stays `.inf`.
     */
    public fun text(value: JsonElement): String =
        if (value is JsonPrimitive && value.isString) value.content else yaml(value, indent = "").trimEnd()

    /** A field Claude Code writes either as a YAML list or as one string of space- or comma-separated names. */
    public fun names(value: JsonElement?): List<String> =
        when {
            value is JsonArray -> {
                value
                    .mapNotNull { (it as? JsonPrimitive)?.takeIf { item -> item.isString }?.content?.trim() }
                    .filter { it.isNotEmpty() }
            }

            value is JsonPrimitive && value.isString -> {
                value.content.split(',', ' ', '\t', '\n', '\r').filter { it.isNotEmpty() }
            }

            else -> {
                emptyList()
            }
        }

    private fun yaml(
        value: JsonElement,
        indent: String,
    ): String =
        when (value) {
            is JsonNull -> {
                "null"
            }

            is JsonPrimitive -> {
                if (value.isString) scalar(value.content) else value.content
            }

            is JsonArray -> {
                value.joinToString("\n") { "$indent-" + after(nested(it, "$indent  ")) }
            }

            is JsonObject -> {
                value.entries.joinToString("\n") { (k, v) ->
                    "$indent${scalar(k)}:" +
                        after(nested(v, "$indent  "))
                }
            }
        }

    private fun after(inner: String): String = if (inner.startsWith("\n")) inner else " $inner"

    // A collection under a key or an item starts on the next line, indented one step further.
    private fun nested(
        value: JsonElement,
        indent: String,
    ): String =
        when {
            value is JsonArray && value.isNotEmpty() -> "\n" + yaml(value, indent)
            value is JsonObject && value.isNotEmpty() -> "\n" + yaml(value, indent)
            value is JsonArray -> "[]"
            value is JsonObject -> "{}"
            else -> yaml(value, indent)
        }

    // A string a YAML reader would take for something else (a number, a boolean, null, a flow or block marker) is
    // quoted; JSON's escapes are YAML's.
    private fun scalar(text: String): String {
        val plain = text.isNotEmpty() && text.first().isLetter() && text.all { it.isLetterOrDigit() || it in PLAIN }
        return if (plain && text.lowercase() !in KEYWORDS) text else JsonPrimitive(text).toString()
    }

    private const val PLAIN = " _./-"
    private val KEYWORDS = setOf("true", "false", "null", "yes", "no", "on", "off")
}

/**
 * A parsed header: typed reads of its fields. A field of the wrong shape is an [ExtException] naming it, so a typo
 * in one file skips that file with a reason instead of loading a half-read definition.
 */
public class Header(
    public val fields: JsonObject,
) {
    /** A scalar field as text; `null` when absent or `null`. A list or a mapping is refused. */
    public fun string(key: String): String? =
        when (val value = fields[key]) {
            null, is JsonNull -> null
            is JsonPrimitive -> value.content
            else -> throw ExtException("frontmatter: `$key` must be text")
        }

    /**
     * A boolean field. YAML 1.2 reads `yes` and `off` as text, so they are refused rather than guessed; a quoted
     * `'true'` is accepted, as the archive's reader accepted it.
     */
    public fun bool(key: String): Boolean? {
        val value = fields[key]?.takeUnless { it is JsonNull } ?: return null
        return (value as? JsonPrimitive)?.content?.let { BOOLEANS[it] }
            ?: throw ExtException("frontmatter: `$key` must be true or false, not `${FrontMatter.text(value)}`")
    }

    /** [FrontMatter.names] of [key]. */
    public fun names(key: String): List<String> = FrontMatter.names(fields[key])

    /** A mapping field as text per key, sorted by key; `null` when absent. Anything but a mapping is refused. */
    public fun texts(key: String): Map<String, String>? =
        when (val value = fields[key]) {
            null, is JsonNull -> null
            is JsonObject -> value.entries.sortedBy { it.key }.associate { it.key to FrontMatter.text(it.value) }
            else -> throw ExtException("frontmatter: `$key` must be a mapping")
        }

    private companion object {
        val BOOLEANS =
            listOf("true", "True", "TRUE").associateWith { true } +
                listOf("false", "False", "FALSE").associateWith { false }
    }
}
