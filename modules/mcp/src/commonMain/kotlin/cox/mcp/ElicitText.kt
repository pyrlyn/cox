package cox.mcp

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** One question as a surface's modal shows it: one line, and the suggested answers. */
public data class Question(
    public val text: String,
    public val options: List<String>,
)

/** A typed answer read against its field. */
public sealed interface Parsed {
    /** The value the server gets; `null` leaves an optional field out. */
    public data class Value(
        public val value: JsonElement?,
    ) : Parsed

    /** Why the answer is not accepted; the question is asked again with it. */
    public data class Rejected(
        public val why: String,
    ) : Parsed
}

/** The question and the options the modal shows for [field]; the modal itself labels which server asks. */
public fun prompt(
    message: String,
    field: Field,
): Question {
    val text =
        buildString {
            append("$message — ${field.label}")
            field.help?.let { append(" ($it)") }
            if (field.kind is Kind.Many) append(" (comma-separated)")
            val default = field.default
            when {
                default != null -> append(" (default: ${shown(field.kind, default)}, Enter keeps it)")
                !field.required -> append(" (optional, Enter skips it)")
            }
        }
    val options =
        when (val kind = field.kind) {
            Kind.Bool -> listOf(YES, NO)
            is Kind.One -> kind.options.map { it.label }
            is Kind.Many -> kind.options.map { it.label }
            is Kind.Text, is Kind.Number -> emptyList()
        }
    return Question(text, options)
}

/** [value] as the person would type it: enum consts as their labels. */
private fun shown(
    kind: Kind,
    value: JsonElement,
): String =
    when {
        kind is Kind.Bool && value is JsonPrimitive && value.booleanOrNull != null -> {
            if (value.booleanOrNull ==
                true
            ) {
                YES
            } else {
                NO
            }
        }

        kind is Kind.One -> {
            labelOf(kind.options, value)
        }

        kind is Kind.Many && value is JsonArray -> {
            value.joinToString(", ") { labelOf(kind.options, it) }
        }

        else -> {
            plain(value)
        }
    }

private fun labelOf(
    options: List<Option>,
    value: JsonElement,
): String = options.firstOrNull { it.value == value }?.label ?: plain(value)

private fun plain(value: JsonElement): String =
    when {
        value is JsonPrimitive && value.isString -> value.content
        value is JsonArray -> value.joinToString(", ") { plain(it) }
        else -> value.toString()
    }

/**
 * The spec's "review and modify before sending": which fields would be sent, and the three ways on. It names the
 * fields, never the answers: a question is recorded in the rollout like any event, and an answer reaches the server
 * only.
 */
public fun review(
    message: String,
    answers: JsonObject,
): Question {
    val summary = if (answers.isEmpty()) "nothing" else answers.keys.joinToString(", ")
    return Question("$message — send $summary?", listOf(SEND, EDIT, DECLINE))
}

/** The person's [answer] to [field] as the value the server gets. */
public fun parse(
    field: Field,
    answer: String,
): Parsed {
    val text = answer.trim()
    return when {
        text.isNotEmpty() -> parseValue(field.kind, text)
        field.default != null -> Parsed.Value(field.default)
        !field.required -> Parsed.Value(null)
        else -> Parsed.Rejected("${field.label} is required")
    }
}

private fun parseValue(
    kind: Kind,
    text: String,
): Parsed =
    when (kind) {
        is Kind.Text -> parseText(kind, text)
        is Kind.Number -> parseNumber(kind, text)
        Kind.Bool -> parseBool(text)
        is Kind.One -> pick(kind.options, text)
        is Kind.Many -> parseMany(kind, text)
    }

private fun parseBool(text: String): Parsed =
    when (text.lowercase()) {
        YES, "y", "true" -> Parsed.Value(JsonPrimitive(true))
        NO, "n", "false" -> Parsed.Value(JsonPrimitive(false))
        else -> Parsed.Rejected("yes or no")
    }

/** An option by its label, or by its const for someone who typed that. */
internal fun pick(
    options: List<Option>,
    text: String,
): Parsed {
    val found =
        options.firstOrNull { it.label.equals(text, ignoreCase = true) }
            ?: options.firstOrNull { (it.value as? JsonPrimitive)?.content == text }
    return found?.let { Parsed.Value(it.value) }
        ?: Parsed.Rejected("one of: ${options.joinToString(", ") { it.label }}")
}

internal const val YES = "yes"
internal const val NO = "no"
internal const val SEND = "send"
internal const val EDIT = "edit"
internal const val DECLINE = "decline"
