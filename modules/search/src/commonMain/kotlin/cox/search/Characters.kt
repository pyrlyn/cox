package cox.search

private const val MAX_BMP = 0xFFFF
private const val SURROGATE_PAIR = 2
private const val SUPPLEMENTARY_BASE = 0x10000
private const val SURROGATE_BITS = 10
private const val ZERO_WIDTH_JOINER = 0x200D
private const val CR = '\r'.code
private const val LF = '\n'.code

private val MARKS =
    setOf(CharCategory.NON_SPACING_MARK, CharCategory.ENCLOSING_MARK, CharCategory.COMBINING_SPACING_MARK)

/**
 * The characters of [text] as a reader counts them: each is the first code point of a grapheme cluster. Common
 * Kotlin has no segmentation table, so a cluster is approximated as a code point with the combining marks after it,
 * a zero width joiner and what it joins, or CR LF.
 */
internal fun characters(text: String): IntArray {
    val out = mutableListOf<Int>()
    var index = 0
    var joined = false
    var previous = -1
    while (index < text.length) {
        val point = codePointAt(text, index)
        index += if (point > MAX_BMP) SURROGATE_PAIR else 1
        val extends = joined || point == ZERO_WIDTH_JOINER || isMark(point) || (previous == CR && point == LF)
        if (!extends || out.isEmpty()) out += point
        joined = point == ZERO_WIDTH_JOINER
        previous = point
    }
    return out.toIntArray()
}

private fun codePointAt(
    text: String,
    index: Int,
): Int {
    val high = text[index]
    val low = text.getOrNull(index + 1)
    return if (high.isHighSurrogate() && low != null && low.isLowSurrogate()) {
        SUPPLEMENTARY_BASE + ((high.code - Char.MIN_HIGH_SURROGATE.code) shl SURROGATE_BITS) +
            (low.code - Char.MIN_LOW_SURROGATE.code)
    } else {
        high.code
    }
}

private fun isMark(point: Int): Boolean = point <= MAX_BMP && point.toChar().category in MARKS

/** The character as a [Char] when it has one; characters beyond the Basic Multilingual Plane have none. */
internal fun bmpChar(point: Int): Char? = if (point <= MAX_BMP) point.toChar() else null

/** [point] in lower case, as the comparison of a case-insensitive atom sees it. */
internal fun foldCase(point: Int): Int = bmpChar(point)?.lowercaseChar()?.code ?: point
