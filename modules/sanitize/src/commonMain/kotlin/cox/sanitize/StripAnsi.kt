package cox.sanitize

/**
 * [text] as plain text for a model: escape sequences, carriage returns and every other control character except
 * newline and tab are dropped, and nothing else is touched. It is not [sanitize]: the output of a command is data the
 * model reads and may write back, so a zero-width or bidi character in it stays; this only stops paying tokens for
 * colour codes and cursor moves.
 */
public fun stripAnsi(text: String): String {
    val cps = text.toCodePoints()
    val out = StringBuilder(text.length)
    var i = 0
    while (i < cps.size) {
        val c = cps[i]
        i =
            when (c) {
                ESC -> {
                    skipEscape(cps, i + 1)
                }

                C1_CSI -> {
                    skipCsi(cps, i + 1)
                }

                C1_OSC, C1_DCS, C1_SOS, C1_PM, C1_APC -> {
                    skipString(cps, i + 1)
                }

                else -> {
                    if (!isDroppedControl(c)) out.appendCp(c)
                    i + 1
                }
            }
    }
    return out.toString()
}

private fun isDroppedControl(c: Int): Boolean =
    when (c) {
        NEWLINE, TAB -> false
        else -> c in 0..LAST_C0 || c == DEL || c in C1_START..C1_END
    }
