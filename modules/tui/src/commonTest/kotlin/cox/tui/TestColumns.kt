package cox.tui

import cox.sanitize.DisplayWidth

/**
 * Display width close enough to the terminal's for the JVM tests: combining marks and joiners take no column, East
 * Asian wide letters and emoji two, everything else one. The POSIX tests measure with tessera's own table.
 */
internal val TEST_COLUMNS: DisplayWidth =
    DisplayWidth { text ->
        var sum = 0
        var i = 0
        while (i < text.length) {
            val high = text[i]
            val pair = high.isHighSurrogate() && i + 1 < text.length
            val point = if (pair) (high.code - 0xD800 shl 10) + (text[i + 1].code - 0xDC00) + 0x10000 else high.code
            sum += columnsOf(point)
            i += if (pair) 2 else 1
        }
        sum
    }

private fun columnsOf(c: Int): Int =
    when {
        c in 0x300..0x36F || c == 0x200D || c in 0xFE00..0xFE0F -> 0
        c in 0x1100..0x115F || c in 0x2E80..0xA4CF || c in 0xAC00..0xD7A3 || c in 0xF900..0xFAFF -> 2
        c in 0xFF00..0xFF60 || c in 0xFFE0..0xFFE6 || c in 0x1F300..0x1FAFF || c >= 0x20000 -> 2
        else -> 1
    }
