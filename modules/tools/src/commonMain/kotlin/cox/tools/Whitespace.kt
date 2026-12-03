package cox.tools

import cox.sanitize.isUnicodeWhitespace

/**
 * Unicode `White_Space`, not [Char.isWhitespace]: that one adds the four separator controls and leaves out NEXT LINE,
 * so a line anchor or a whitespace-insensitive match would treat those characters differently from what a reader sees.
 */
internal fun Char.isUnicodeSpace(): Boolean = isUnicodeWhitespace(code)

/** The runs of [text] between whitespace; leading, trailing and repeated whitespace yield no empty word. */
internal fun words(text: String): List<String> {
    val out = ArrayList<String>()
    var start = -1
    for (i in text.indices) {
        val space = text[i].isUnicodeSpace()
        if (!space && start < 0) start = i
        if (space && start >= 0) {
            out += text.substring(start, i)
            start = -1
        }
    }
    if (start >= 0) out += text.substring(start)
    return out
}
