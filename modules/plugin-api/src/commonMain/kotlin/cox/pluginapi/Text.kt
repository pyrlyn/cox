package cox.pluginapi

import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

// Text rules the archive wrote over Rust strings: its lengths are bytes or Unicode scalar values, never UTF-16 units.

internal fun String.codePointLength(): Int =
    length - zipWithNext().count { (a, b) -> a.isHighSurrogate() && b.isLowSurrogate() }

/** The first [max] Unicode scalar values; a surrogate pair is never cut in half. */
internal fun String.takeCodePoints(max: Int): String {
    var end = 0
    var taken = 0
    while (end < length && taken < max) {
        end +=
            if (this[end].isHighSurrogate() && end + 1 < length && this[end + 1].isLowSurrogate()) SURROGATE_PAIR else 1
        taken++
    }
    return substring(0, end)
}

internal fun String.utf8Length(): Int = encodeToByteArray().size

internal fun Char.isAsciiLower(): Boolean = this in 'a'..'z'

internal fun Char.isAsciiDigit(): Boolean = this in '0'..'9'

internal fun Char.isAsciiLetter(): Boolean = isAsciiLower() || this in 'A'..'Z'

internal fun Char.isAsciiAlphanumeric(): Boolean = isAsciiLetter() || isAsciiDigit()

/** Rust's `to_ascii_lowercase`: non-ASCII letters stay as they are. */
internal fun String.asciiLowercase(): String = map { if (it in 'A'..'Z') it.lowercaseChar() else it }.joinToString("")

/** Rust's `{:?}` of a string, so an error names a value the way the archive's did. */
internal fun String.debugQuoted(): String =
    buildString {
        append('"')
        for (char in this@debugQuoted) {
            when (char) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '\u0000' -> append("\\0")
                else -> if (char.isControlCode()) append("\\u{${char.code.toString(HEX)}}") else append(char)
            }
        }
        append('"')
    }

private const val HEX = 16
private const val SURROGATE_PAIR = 2

internal fun Char.isControlCode(): Boolean = this < ' ' || this in '\u007f'..'\u009f'

/**
 * A string map written in key order, as the archive's `BTreeMap` was, so the bytes of a request do not depend on how
 * the map was built.
 */
internal object SortedStringMapSerializer : KSerializer<Map<String, String>> {
    private val delegate = MapSerializer(String.serializer(), String.serializer())

    override val descriptor = delegate.descriptor

    override fun serialize(
        encoder: Encoder,
        value: Map<String, String>,
    ) = delegate.serialize(encoder, value.entries.sortedBy { it.key }.associate { it.key to it.value })

    override fun deserialize(decoder: Decoder): Map<String, String> = delegate.deserialize(decoder)
}
