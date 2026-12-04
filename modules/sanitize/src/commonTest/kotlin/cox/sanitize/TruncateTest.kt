package cox.sanitize

import kotlin.test.Test
import kotlin.test.assertEquals

private const val CJK_FIRST = 0x4E00
private const val CJK_LAST = 0x9FFF
private const val COMBINING_ACUTE = 0x0301

/** A width table just large enough for the tests: wide ideographs, a zero-width accent, one column otherwise. */
private val columns =
    DisplayWidth { text ->
        text.toCodePoints().sumOf { point ->
            val wide: Int =
                when (point) {
                    in CJK_FIRST..CJK_LAST -> 2
                    COMBINING_ACUTE -> 0
                    else -> 1
                }
            wide
        }
    }

class TruncateTest {
    @Test
    fun truncateCountsColumnsNotBytes() {
        assertEquals("漢字…", truncate("漢字漢字", 5, "…", columns))
        assertEquals("short", truncate("short", 10, "…", columns))
        assertEquals("abc...", truncate("abcdefgh", 6, "...", columns))
    }

    @Test
    fun aWideCharacterThatWouldOverflowIsLeftOut() {
        assertEquals("漢…", truncate("漢字漢", 4, "…", columns))
    }

    @Test
    fun aCombiningMarkStaysWithItsLetterAndPairsAreNotSplit() {
        assertEquals("é…", truncate("éabc", 2, "…", columns))
        assertEquals("😀…", truncate("😀😀😀", 2, "…", columns))
    }

    @Test
    fun anEllipsisWiderThanTheRoomStillMarksTheCut() {
        assertEquals("...", truncate("abcdef", 2, "...", columns))
    }
}
