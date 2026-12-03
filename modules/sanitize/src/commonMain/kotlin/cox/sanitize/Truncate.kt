package cox.sanitize

/**
 * [text] cut to at most [width] columns as [columns] counts them, with [ellipsis] marking the cut. The ellipsis is a
 * parameter because a terminal without Unicode gets `...` where another gets `…`.
 */
public fun truncate(
    text: String,
    width: Int,
    ellipsis: String,
    columns: DisplayWidth,
): String =
    if (columns.of(text) <= width) {
        text
    } else {
        val room = (width - columns.of(ellipsis)).coerceAtLeast(0)
        val kept = StringBuilder()
        var used = 0
        for (point in text.toCodePoints()) {
            val glyph = StringBuilder().apply { appendCp(point) }
            used += columns.of(glyph.toString())
            if (used > room) break
            kept.append(glyph)
        }
        kept.append(ellipsis).toString()
    }
