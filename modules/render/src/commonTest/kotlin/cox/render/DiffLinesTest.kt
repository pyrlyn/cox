package cox.render

import cox.protocol.Diff
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DiffLinesTest {
    @Test
    fun countsSkipFileMarkers() {
        assertEquals(2 to 1, diffCounts("--- a/x\n+++ b/x\n@@ -1,2 +1,2 @@\n-old\n+new\n+more\n context\n"))
    }

    @Test
    fun theHeaderCountsAndACollapsedDiffIsOnlyTheHeader() {
        val d = Diff("src/x.rs", "@@ -1 +1 @@\n-a\n+b\n")
        val lines = diffLines(d, look().copy(showDiffs = false))
        assertEquals(listOf("  ± src/x.rs  +1 −1"), lines.texts())
    }

    @Test
    fun anAddedHunkBodyIsHighlightedUnderAColouredMarker() {
        val out = diffLines(Diff("src/x.rs", "@@ -1 +1,2 @@\n let x = 1;\n+fn main() {}\n"), look())
        val added = out[3]
        assertEquals("  +fn main() {}", added.text)
        assertEquals(look().colors.diffAdd, added.spans[0].style.fg)
        assertTrue(added.spans.size > 2, "${added.spans}")
    }

    @Test
    fun aPairPastTheWordDiffCapKeepsItsLineColour() {
        val long = "x".repeat(WORD_DIFF_CAP + 1)
        val out = diffLines(Diff("NOTES", "@@ -1 +1 @@\n-$long\n+${long}y\n"), look())
        assertEquals(1, out[3].spans.size, "${out[3].spans}")
        assertEquals(look().colors.diffAdd, out[3].spans[0].style.fg)
    }

    @Test
    fun aReplacedPairMarksOnlyTheChangedWord() {
        val out = diffLines(Diff("NOTES", "@@ -1 +1 @@\n-a old b\n+a new b\n"), look())
        val changed = out[3].spans.filter { it.style.fg == look().colors.diffAdd && it.text.isNotBlank() }
        assertEquals(listOf("+", "new"), changed.map { it.text.trim() })
    }

    @Test
    fun fitCutsWithAnEllipsisAndPadsToTheExactWidth() {
        val cut = fit(listOf(Span("abcdef\tg")), 5, "…", COLUMNS)
        assertEquals(5, cut.sumOf { COLUMNS.of(it.text) })
        assertEquals("abcd…", Line(cut).text)
        assertEquals("ab   ", Line(fit(listOf(Span("ab")), 5, "…", COLUMNS)).text)
    }

    @Test
    fun layoutIsSideOnlyFrom120ColumnsAndNeverWhenStacked() {
        assertEquals(DiffLayout.Stacked, DiffLayout.pick(DiffMode.AUTO, 119))
        assertEquals(DiffLayout.Side(59, 59), DiffLayout.pick(DiffMode.SIDE, 121))
        assertEquals(DiffLayout.Stacked, DiffLayout.pick(DiffMode.STACKED, 200))
        assertEquals(DiffMode.AUTO, DiffMode.parse("bogus"))
    }

    @Test
    fun aSideBySideRowFitsBothPanes() {
        val wide = look(width = 121).copy(diff = DiffMode.SIDE)
        val out = diffLines(Diff("NOTES", "@@ -1 +1 @@\n-left\n+right\n"), wide)
        assertTrue(out.drop(2).all { COLUMNS.of(it.text) <= 121 }, out.texts().joinToString("\n"))
        assertTrue("left" in out[2].text && "right" in out[2].text, out[2].text)
    }

    @Test
    fun splitPatchSplitsAtItsHeadersAndKeepsHunks() {
        val patch =
            "diff --git a/src/x.rs b/src/x.rs\nindex 1..2 100644\n--- a/src/x.rs\n+++ b/src/x.rs\n" +
                "@@ -1 +1 @@\n-a\n+b\n" +
                "diff --git a/new file b/new file\nnew file mode 100644\n--- /dev/null\n+++ b/new file\n" +
                "@@ -0,0 +1 @@\n+hello\n"
        val files = splitPatch(patch)
        assertEquals(listOf("src/x.rs", "new file"), files.map { it.path })
        assertTrue(files[0].unified.startsWith("index 1..2"))
        assertEquals(1 to 1, diffCounts(files[0].unified))
        assertEquals(1 to 0, diffCounts(files[1].unified))
        assertEquals(emptyList(), splitPatch(""))
    }

    @Test
    fun theDiffViewSaysWhenThereIsNothingToShow() {
        assertEquals("  no changes", diffViewLines("", look()).last().text)
    }

    @Test
    fun aDiffOfAnUnknownFileTypeStaysPlain() {
        val out = diffLines(Diff("NOTES", "@@ -1 +1 @@\n+hello\n"), look())
        assertEquals("  +hello", out[2].text)
        assertEquals(1, out[2].spans.size)
    }
}
