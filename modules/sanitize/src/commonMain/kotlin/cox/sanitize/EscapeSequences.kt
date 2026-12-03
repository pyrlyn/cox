package cox.sanitize

private const val LEFT_BRACKET: Int = '['.code
private const val RIGHT_BRACKET: Int = ']'.code
private const val UPPER_P: Int = 'P'.code
private const val UPPER_X: Int = 'X'.code
private const val CARET: Int = '^'.code
private const val UNDERSCORE: Int = '_'.code
private const val OPEN_PAREN: Int = '('.code
private const val CLOSE_PAREN: Int = ')'.code
private const val ASTERISK: Int = '*'.code
private const val PLUS: Int = '+'.code
private const val HASH: Int = '#'.code
private const val PERCENT: Int = '%'.code

private const val NOT_A_TERMINATOR: Int = -1
private const val TWO_CHARACTER_ESCAPE: Int = 2

/**
 * After an ESC: the index just past the sequence it introduces. An escape at the very end introduces nothing, and
 * any unknown follower is a two-character escape such as `ESC c` or `ESC 7`.
 */
internal fun skipEscape(
    cps: IntArray,
    i: Int,
): Int =
    when (cps.getOrNull(i)) {
        LEFT_BRACKET -> skipCsi(cps, i + 1)

        RIGHT_BRACKET, UPPER_P, UPPER_X, CARET, UNDERSCORE -> skipString(cps, i + 1)

        // A charset or line-attribute selector takes one more character (`ESC ( 0`).
        OPEN_PAREN, CLOSE_PAREN, ASTERISK, PLUS, HASH, PERCENT -> minOf(i + TWO_CHARACTER_ESCAPE, cps.size)

        null -> i

        else -> i + 1
    }

/**
 * CSI: parameter and intermediate bytes up to a final byte in 0x40-0x7E. A newline ends an unterminated sequence so
 * it cannot eat the next line.
 */
internal fun skipCsi(
    cps: IntArray,
    start: Int,
): Int {
    var i = start
    while (i < cps.size && cps[i] != NEWLINE) {
        val c = cps[i]
        i += 1
        if (c in CSI_FINAL_START..CSI_FINAL_END) return i
    }
    return i
}

/**
 * OSC/DCS/SOS/PM/APC: up to BEL or ST (`ESC \` or U+009C). A newline ends an unterminated one for the same reason
 * as for CSI.
 */
internal fun skipString(
    cps: IntArray,
    start: Int,
): Int {
    var i = start
    while (i < cps.size) {
        val terminator = terminatorLength(cps, i)
        if (terminator != NOT_A_TERMINATOR) return i + terminator
        i += 1
    }
    return i
}

/** How many characters at [i] still belong to the string: 0 for a newline, 1 for BEL/ST, 2 for `ESC \`, else -1. */
private fun terminatorLength(
    cps: IntArray,
    i: Int,
): Int =
    when {
        cps[i] == NEWLINE -> 0
        cps[i] == BEL || cps[i] == C1_ST -> 1
        cps[i] == ESC && cps.getOrNull(i + 1) == BACKSLASH -> TWO_CHARACTER_ESCAPE
        else -> NOT_A_TERMINATOR
    }
