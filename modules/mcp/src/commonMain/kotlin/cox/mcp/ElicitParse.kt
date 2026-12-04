package cox.mcp

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

internal fun parseText(
    kind: Kind.Text,
    text: String,
): Parsed {
    // The spec counts characters, not UTF-16 units.
    val length = text.count { !it.isLowSurrogate() }
    val why =
        when {
            kind.minLen != null && length < kind.minLen -> "at least ${kind.minLen} characters"
            kind.maxLen != null && length > kind.maxLen -> "at most ${kind.maxLen} characters"
            kind.format != null && !matches(kind.format, text) -> formatHint(kind.format)
            else -> null
        }
    return if (why == null) Parsed.Value(JsonPrimitive(text)) else Parsed.Rejected(why)
}

internal fun parseNumber(
    kind: Kind.Number,
    text: String,
): Parsed {
    val number = if (kind.integer) text.toLongOrNull()?.toDouble() else text.toDoubleOrNull()?.takeIf { it.isFinite() }
    val why =
        when {
            number == null -> if (kind.integer) "a whole number" else "a number"
            kind.min != null && number < kind.min -> "at least ${shownNumber(kind.min)}"
            kind.max != null && number > kind.max -> "at most ${shownNumber(kind.max)}"
            else -> null
        }
    val value: JsonElement? =
        if (kind.integer) {
            text.toLongOrNull()?.let {
                JsonPrimitive(it)
            }
        } else {
            number?.let { JsonPrimitive(it) }
        }
    return if (why == null) Parsed.Value(value) else Parsed.Rejected(why)
}

internal fun parseMany(
    kind: Kind.Many,
    text: String,
): Parsed {
    val picked = mutableListOf<JsonElement>()
    for (part in text.split(',').map { it.trim() }.filter { it.isNotEmpty() }) {
        when (val one = pick(kind.options, part)) {
            is Parsed.Rejected -> return one
            is Parsed.Value -> one.value?.takeIf { it !in picked }?.let { picked += it }
        }
    }
    val count = picked.size.toLong()
    return when {
        kind.min != null && count < kind.min -> Parsed.Rejected("pick at least ${kind.min}")
        kind.max != null && count > kind.max -> Parsed.Rejected("pick at most ${kind.max}")
        else -> Parsed.Value(JsonArray(picked))
    }
}

/** A bound as the person typed it: `150`, not `150.0`. */
private fun shownNumber(value: Double): String =
    if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString()

private fun matches(
    format: Format,
    text: String,
): Boolean =
    when (format) {
        Format.EMAIL -> isEmail(text)
        Format.URI -> isUri(text)
        Format.DATE -> isDate(text)
        Format.DATE_TIME -> isDateTime(text)
    }

private fun formatHint(format: Format): String =
    when (format) {
        Format.EMAIL -> "an email address like name@example.com"
        Format.URI -> "a URI with a scheme, like https://example.com"
        Format.DATE -> "a date like 2026-09-28"
        Format.DATE_TIME -> "a date and time like 2026-09-28T14:30:00Z"
    }

private fun isEmail(text: String): Boolean {
    val local = text.substringBefore('@', "")
    val domain = text.substringAfter('@', "")
    return local.isNotEmpty() && '@' !in domain && '.' in domain && !domain.startsWith('.') && !domain.endsWith('.') &&
        text.none { it.isWhitespace() }
}

/** A scheme and a colon (RFC 3986 section 3.1) with something after it; the server checks the rest. */
private fun isUri(text: String): Boolean {
    val scheme = text.substringBefore(':', "")
    val rest = text.substringAfter(':', "")
    return scheme.firstOrNull()?.let { it in 'a'..'z' || it in 'A'..'Z' } == true &&
        scheme.all { it.isAsciiLetterOrDigit() || it in "+-." } && rest.isNotEmpty() && text.none { it.isWhitespace() }
}

private fun Char.isAsciiLetterOrDigit(): Boolean = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'
