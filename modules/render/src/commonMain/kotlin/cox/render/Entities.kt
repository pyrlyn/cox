package cox.render

import org.intellij.markdown.html.entities.Entities

// The parser's own converter writes HTML (`&amp;` stays `&amp;`), but a terminal prints the character, so the
// references are resolved here against the parser's entity table.
private val REFERENCE =
    Regex("""&(?:#[xX]([0-9a-fA-F]{1,6})|#([0-9]{1,7})|[a-zA-Z][a-zA-Z0-9]*);|\\([!-/:-@\[-`{-~])""")

private const val HEX_RADIX = 16
private const val REPLACEMENT = 0xFFFD
private const val LAST_CODE_POINT = 0x10FFFF
private const val FIRST_SURROGATE = 0xD800
private const val LAST_SURROGATE = 0xDFFF
private const val SUPPLEMENTARY = 0x10000
private const val LOW_BITS = 10
private const val LOW_MASK = 0x3FF
private const val LOW_SURROGATE = 0xDC00

/** [text] with its character references and backslash escapes replaced by the characters they stand for. */
internal fun decodeEntities(text: String): String =
    REFERENCE.replace(text) { m ->
        val (hex, decimal, escaped) = m.destructured
        when {
            escaped.isNotEmpty() -> escaped
            hex.isNotEmpty() -> character(hex.toInt(HEX_RADIX))
            decimal.isNotEmpty() -> character(decimal.toInt())
            else -> Entities.map[m.value]?.let(::character) ?: m.value
        }
    }

/** The text of [codePoint]; NUL, a surrogate or a value past Unicode is U+FFFD, as CommonMark says. */
private fun character(codePoint: Int): String {
    val valid = codePoint in 1..LAST_CODE_POINT && codePoint !in FIRST_SURROGATE..LAST_SURROGATE
    val c = if (valid) codePoint else REPLACEMENT
    if (c < SUPPLEMENTARY) return c.toChar().toString()
    val offset = c - SUPPLEMENTARY
    return charArrayOf(
        (FIRST_SURROGATE + (offset shr LOW_BITS)).toChar(),
        (LOW_SURROGATE + (offset and LOW_MASK)).toChar(),
    ).concatToString()
}
