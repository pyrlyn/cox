package cox.core

import cox.protocol.ArchiveId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The cut of one result (the archive's `truncate.rs`). */
class VisibleTextTest {
    private val id = ArchiveId("01ARZ3NDEKTSV4RRFFQ69G5FAV")

    private fun numbered(count: Int): String = (1..count).joinToString("\n") { "line $it" }

    @Test
    fun aTextWithinTheLimitStaysAsItIs() {
        assertEquals("a\r\nb\n", VisibleText.of("a\r\nb\n", id, VisibleLimits(5, 1, 1)))
    }

    @Test
    fun aLongTextKeepsItsEndsAndNamesTheLinesBetween() {
        val cut = VisibleText.of(numbered(300), id, VisibleLimits(200, 3, 2))

        assertEquals(
            "line 1\nline 2\nline 3\n[… 3 KiB archived; expand #$id lines 4–298]\nline 299\nline 300",
            cut,
        )
    }

    @Test
    fun theTailGoesBeforeTheHeadWhenTheEndsAreTooLong() {
        val cut = VisibleText.of(numbered(300), id, VisibleLimits(90, 3, 2))

        assertTrue(cut.startsWith("line 1\n"), cut)
        assertTrue(cut.endsWith("–300]"), cut)
        assertTrue(cut.encodeToByteArray().size <= 90, cut)
    }

    /** `expand` is cut like any other tool, so a marker alone would put the line out of reach for good. */
    @Test
    fun aTextWithNoLineShortEnoughStaysWhole() {
        val json = "{\"a\":\"${"x".repeat(500)}\"}"

        assertEquals(json, VisibleText.of(json, id, VisibleLimits(100, 3, 2)))
        assertEquals(json, VisibleText.folded(json, id, VisibleLimits(100, 3, 2)))
    }

    @Test
    fun linesThatDifferInDigitsFoldFromThreeOn() {
        val lines = listOf("Compiling 1/9", "Compiling 2/9", "Compiling 3/9", "ok 1", "ok 2", "done")

        assertEquals(listOf("Compiling 1/9 (×3)", "ok 1", "ok 2", "done"), VisibleText.fold(lines))
    }

    @Test
    fun aDiagnosticFoldsOnlyWithItsExactRepeats() {
        val different = listOf("error: a.kt:1", "error: a.kt:2", "error: a.kt:3")
        assertEquals(different, VisibleText.fold(different))

        assertEquals(listOf("Warning: x 1 (×3)"), VisibleText.fold(List(3) { "Warning: x 1" }))
    }

    /** What was folded away is still named, even when the text was short. */
    @Test
    fun aFoldedTextNamesItsArchiveRow() {
        val limits = VisibleLimits(200, 3, 2)
        val output = "tick 1\ntick 2\ntick 3\nend"

        assertEquals(
            "tick 1 (×3)\nend\n[… 1 KiB archived; repeated lines folded; expand #$id]",
            VisibleText.folded(output, id, limits),
        )
        assertEquals("a\nb", VisibleText.folded("a\nb", id, limits))
    }
}
