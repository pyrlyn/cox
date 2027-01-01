package cox.sanitize

internal const val ESC: Int = 0x1B
internal const val BEL: Int = 0x07
internal const val NEWLINE: Int = 0x0A
internal const val TAB: Int = 0x09
internal const val DEL: Int = 0x7F
internal const val LAST_C0: Int = 0x1F
internal const val C1_START: Int = 0x80
internal const val C1_END: Int = 0x9F
internal const val C1_DCS: Int = 0x90
internal const val C1_SOS: Int = 0x98
internal const val C1_CSI: Int = 0x9B
internal const val C1_ST: Int = 0x9C
internal const val C1_OSC: Int = 0x9D
internal const val C1_PM: Int = 0x9E
internal const val C1_APC: Int = 0x9F

internal const val CSI_FINAL_START: Int = 0x40
internal const val CSI_FINAL_END: Int = 0x7E
internal const val BACKSLASH: Int = 0x5C

internal const val BIDI_EMBEDDING_START: Int = 0x202A
internal const val BIDI_EMBEDDING_END: Int = 0x202E
internal const val BIDI_ISOLATE_START: Int = 0x2066
internal const val BIDI_ISOLATE_END: Int = 0x2069

internal const val ZERO_WIDTH_SPACE: Int = 0x200B
internal const val ZERO_WIDTH_NON_JOINER: Int = 0x200C
internal const val ZERO_WIDTH_JOINER: Int = 0x200D
internal const val WORD_JOINER: Int = 0x2060
internal const val BYTE_ORDER_MARK: Int = 0xFEFF

// The Unicode White_Space property, which is not what `Char.isWhitespace` answers: that one adds U+001C..U+001F and
// leaves out U+0085, and a secret scanner must stop at exactly the characters a reader sees as a gap.
private const val LAST_LINE_CONTROL: Int = 0x0D
private const val SPACE: Int = 0x20
private const val NEXT_LINE: Int = 0x85
private const val NO_BREAK_SPACE: Int = 0xA0
private const val OGHAM_SPACE_MARK: Int = 0x1680
private const val EN_QUAD: Int = 0x2000
private const val HAIR_SPACE: Int = 0x200A
private const val LINE_SEPARATOR: Int = 0x2028
private const val PARAGRAPH_SEPARATOR: Int = 0x2029
private const val NARROW_NO_BREAK_SPACE: Int = 0x202F
private const val MEDIUM_MATHEMATICAL_SPACE: Int = 0x205F
private const val IDEOGRAPHIC_SPACE: Int = 0x3000

private const val SUPPLEMENTARY_START: Int = 0x10000
private const val SURROGATE_OFFSET: Int = 0x400
private const val HIGH_SURROGATE_BASE: Int = 0xD800
private const val LOW_SURROGATE_BASE: Int = 0xDC00
private const val SURROGATE_SHIFT: Int = 10
private const val SURROGATE_PAIR_LENGTH: Int = 2

/** Whether the code point [cp] has the Unicode White_Space property. */
public fun isUnicodeWhitespace(cp: Int): Boolean =
    when (cp) {
        in TAB..LAST_LINE_CONTROL,
        SPACE,
        NEXT_LINE,
        NO_BREAK_SPACE,
        OGHAM_SPACE_MARK,
        in EN_QUAD..HAIR_SPACE,
        LINE_SEPARATOR,
        PARAGRAPH_SEPARATOR,
        NARROW_NO_BREAK_SPACE,
        MEDIUM_MATHEMATICAL_SPACE,
        IDEOGRAPHIC_SPACE,
        -> true

        else -> false
    }

internal fun isZeroWidth(cp: Int): Boolean =
    cp in ZERO_WIDTH_SPACE..ZERO_WIDTH_JOINER ||
        cp == WORD_JOINER ||
        cp == BYTE_ORDER_MARK

/**
 * The text as Unicode scalar values. A `String` is UTF-16, so a character above U+FFFF is two `Char`s; the guard
 * classifies whole characters, never half of one. A lone surrogate has no partner and stays as its own value.
 */
internal fun String.toCodePoints(): IntArray {
    val out = IntArray(length)
    var count = 0
    var i = 0
    while (i < length) {
        val high = this[i]
        val low = if (i + 1 < length) this[i + 1] else ' '
        if (high.isHighSurrogate() && low.isLowSurrogate()) {
            out[count++] = SUPPLEMENTARY_START +
                ((high.code - HIGH_SURROGATE_BASE) shl SURROGATE_SHIFT) +
                (low.code - LOW_SURROGATE_BASE)
            i += SURROGATE_PAIR_LENGTH
        } else {
            out[count++] = high.code
            i += 1
        }
    }
    return out.copyOf(count)
}

/** Appends the code point [cp], as a surrogate pair when it needs one. */
public fun StringBuilder.appendCp(cp: Int): StringBuilder {
    if (cp < SUPPLEMENTARY_START) {
        append(cp.toChar())
    } else {
        val offset = cp - SUPPLEMENTARY_START
        append((HIGH_SURROGATE_BASE + (offset shr SURROGATE_SHIFT)).toChar())
        append((LOW_SURROGATE_BASE + (offset % SURROGATE_OFFSET)).toChar())
    }
    return this
}
