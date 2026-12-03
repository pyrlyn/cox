package cox.sanitize

// Marks are the visible glyphs a user with verbose output sees where something was cut.
private const val MARK_ESCAPE: String = "\u241B" // symbol for escape
private const val MARK_DELETE: String = "\u2421" // symbol for delete
private const val MARK_BIDI: String = "\u21C4" // rightwards arrow over leftwards arrow
private const val MARK_ZERO_WIDTH: String = "\u2205" // empty set
private const val CONTROL_PICTURES: Int = 0x2400

private const val NO_CHARACTER: Int = -1

/**
 * Makes [s] safe to print on a terminal. A string a model, a tool, an MCP server or a file wrote is untrusted: an
 * escape sequence in it can move the cursor, set the title, write the clipboard or hide text, and a bidi control can
 * reorder what the user reads. So everything below is removed: escape sequences (ESC, CSI, OSC, DCS, SOS, PM and APC
 * with their 8-bit C1 forms), C0 controls other than newline and tab, the other C1 controls, DEL, bidi overrides and
 * isolates, and zero-width characters in runs. A lone joiner between two visible characters is script shaping
 * (emoji sequences, Persian) and stays.
 */
public fun sanitize(s: String): String = sanitizeWith(s, marks = false)

/**
 * Like [sanitize]; with [marks] a glyph stays where each removal happened (the escape symbol for an escape
 * sequence or C1 control, the control picture for a C0 character, the delete symbol for DEL, an arrow pair for a
 * bidi control, the empty set for a zero-width run) so a user with verbose output sees that something was cut.
 */
public fun sanitizeWith(
    s: String,
    marks: Boolean,
): String = Sanitizer(s.toCodePoints(), marks).run()

private class Sanitizer(
    private val cps: IntArray,
    private val marks: Boolean,
) {
    private val out = StringBuilder()
    private var last = NO_CHARACTER

    fun run(): String {
        var i = 0
        while (i < cps.size) i = step(i)
        return out.toString()
    }

    /** Handles the character at [i] and returns the index of the next one to look at. */
    private fun step(i: Int): Int =
        when (val c = cps[i]) {
            ESC -> removed(skipEscape(cps, i + 1), MARK_ESCAPE)
            C1_CSI -> removed(skipCsi(cps, i + 1), MARK_ESCAPE)
            C1_OSC, C1_DCS, C1_SOS, C1_PM, C1_APC -> removed(skipString(cps, i + 1), MARK_ESCAPE)
            else -> single(i, c)
        }

    private fun single(
        i: Int,
        c: Int,
    ): Int = if (isZeroWidth(c)) zeroWidth(i, c) else removedOrKept(i, c)

    private fun removedOrKept(
        i: Int,
        c: Int,
    ): Int {
        when {
            c in C1_START..C1_END -> {
                mark(MARK_ESCAPE)
            }

            c == NEWLINE || c == TAB -> {
                keep(c)
            }

            c in 0..LAST_C0 -> {
                mark(controlPicture(c))
            }

            c == DEL -> {
                mark(MARK_DELETE)
            }

            c in BIDI_EMBEDDING_START..BIDI_EMBEDDING_END || c in BIDI_ISOLATE_START..BIDI_ISOLATE_END -> {
                mark(MARK_BIDI)
            }

            else -> {
                keep(c)
            }
        }
        return i + 1
    }

    private fun zeroWidth(
        i: Int,
        c: Int,
    ): Int {
        if (isShapingJoiner(i, c)) {
            keep(c)
            return i + 1
        }
        var end = i + 1
        while (end < cps.size && isZeroWidth(cps[end])) end += 1
        mark(MARK_ZERO_WIDTH)
        return end
    }

    /** A lone ZWJ/ZWNJ between two visible characters is script shaping; anything else hides or pads text. */
    private fun isShapingJoiner(
        i: Int,
        c: Int,
    ): Boolean {
        if (c != ZERO_WIDTH_NON_JOINER && c != ZERO_WIDTH_JOINER) return false
        val next = cps.getOrNull(i + 1)
        val nextVisible = next != null && !isUnicodeWhitespace(next) && !isZeroWidth(next)
        val previousVisible = last != NO_CHARACTER && !isUnicodeWhitespace(last)
        return previousVisible && nextVisible
    }

    private fun removed(
        next: Int,
        glyph: String,
    ): Int {
        mark(glyph)
        return next
    }

    private fun controlPicture(c: Int): String = (CONTROL_PICTURES + c).toChar().toString()

    private fun mark(glyph: String) {
        if (marks) {
            out.append(glyph)
            last = glyph.last().code
        }
    }

    private fun keep(c: Int) {
        out.appendCp(c)
        last = c
    }
}
