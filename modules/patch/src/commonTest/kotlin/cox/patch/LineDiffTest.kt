package cox.patch

import kotlin.test.Test
import kotlin.test.assertEquals

class LineDiffTest {
    private val before = (1..20).joinToString("") { "line $it\n" }
    private val after = before.replace("line 2\n", "line two\n").replace("line 18\n", "line eighteen\n")

    @Test
    fun changesFarApartAreTwoHunksWithThreeLinesOfContext() {
        val hunks = lineHunks(before, after)
        assertEquals(2, hunks.size)
        assertEquals(
            "@@ -1,5 +1,5 @@\n line 1\n-line 2\n+line two\n line 3\n line 4\n line 5\n",
            hunks.first().unified(),
        )
        assertEquals(
            "@@ -15,6 +15,6 @@",
            hunks
                .last()
                .unified()
                .lines()
                .first(),
        )
    }

    @Test
    fun changesSixEqualLinesApartShareAHunk() {
        val near = before.replace("line 9\n", "line nine\n")
        assertEquals(1, lineHunks(before, before.replace("line 2\n", "x\n").replace("line 9\n", "y\n")).size)
        assertEquals(1, lineHunks(before, near).size)
    }

    @Test
    fun equalTextsHaveNoHunkAndLineEndsAreKept() {
        assertEquals(emptyList(), lineHunks("a\n", "a\n"))
        assertEquals(listOf("a\r\n", "b"), linesWithEnds("a\r\nb"))
        assertEquals(1, lineHunks("a\r\n", "a\n").size)
    }
}
