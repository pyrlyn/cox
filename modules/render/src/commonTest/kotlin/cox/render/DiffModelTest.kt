package cox.render

import cox.protocol.Diff
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class DiffModelTest {
    private fun model(
        path: String,
        unified: String,
    ) = diffModel(Diff(path, unified), SCRIPTED)

    @Test
    fun eachHunkNumbersItsLinesFromItsOwnHeader() {
        val unified =
            "--- a/x.rs\n+++ b/x.rs\n@@ -3,2 +3,2 @@ fn a\n ctx\n-old\n+new\n" +
                "@@ -40 +40,2 @@\n keep\n+more\n\\ No newline at end of file\n"
        val m = model("x.rs", unified)
        assertEquals(listOf("@@ -3,2 +3,2 @@ fn a", "@@ -40 +40,2 @@"), m.hunks.map { it.header })
        assertEquals(
            listOf(
                listOf(
                    Triple(DiffLineKind.CONTEXT, 3, 3),
                    Triple(DiffLineKind.DEL, 4, null),
                    Triple(DiffLineKind.ADD, null, 4),
                ),
                listOf(Triple(DiffLineKind.CONTEXT, 40, 40), Triple(DiffLineKind.ADD, null, 41)),
            ),
            m.hunks.map { h -> h.lines.map { Triple(it.kind, it.old, it.new) } },
        )
    }

    @Test
    fun aKnownExtensionHighlightsTheBodyWithoutItsMarker() {
        val spans = model("x.rs", "@@ -1 +1 @@\n+fn main() {}\n").hunks[0].lines[0].spans
        assertEquals("fn main() {}", spans.joinToString("") { it.text })
        assertTrue(spans.size > 1 && spans.all { it.rgb != null })
    }

    @Test
    fun aOneWordChangeMarksThatWordOnBothLines() {
        val lines = model("x.rs", "@@ -1 +1 @@\n-let a = old + 1;\n+let a = new + 1;\n").hunks[0].lines

        fun marked(l: DiffLine): List<String> {
            val text = l.spans.joinToString("") { it.text }
            return l.words.map { text.substring(it.start, it.end) }
        }
        assertEquals(listOf("old"), marked(lines[0]))
        assertEquals(listOf("new"), marked(lines[1]))
        // A span ends at each edge, so a view marks whole spans.
        for (l in lines) {
            val ends = l.spans.runningFold(0) { at, s -> at + s.text.length }
            assertTrue(l.words.all { it.start in ends && it.end in ends }, "$l")
        }
    }

    @Test
    fun onlyAPairedLineWithinTheCapCarriesWords() {
        val long = "x".repeat(WORD_DIFF_CAP + 1)
        val capped = model("NOTES", "@@ -1,2 +1,3 @@\n ctx\n-$long\n+${long}y\n+extra\n")
        assertTrue(capped.hunks[0].lines.all { it.words.isEmpty() })
        val m = model("NOTES", "@@ -1 +1,2 @@\n-a b\n+a c\n+d\n")
        assertEquals(listOf(1, 1, 0), m.hunks[0].lines.map { it.words.size })
    }

    @Test
    fun alignZipsARemovedRunAgainstTheAddedRunAfterIt() {
        val (rows, _) = parseDiff("@@ -1,3 +1,2 @@\n-a\n-b\n-c\n+x\n+y\n k\n")
        val pairs =
            align(rows).map {
                when (it) {
                    is Aligned.Meta -> it.row to null
                    is Aligned.Pair -> it.left to it.right
                }
            }
        assertEquals(listOf(0 to null, 1 to 4, 2 to 5, 3 to null, 6 to 6), pairs)
    }

    @Test
    fun aFileWithoutAnExtensionStaysPlain() {
        val lines = model("NOTES", "@@ -1 +1,2 @@\n-a\n+b\n+\n").hunks[0].lines
        assertEquals(listOf(StyledSpan("a")), lines[0].spans)
        assertEquals(emptyList(), lines[2].spans)
    }

    @Test
    fun everyHighlightedRunCarriesTheLightVariantToo() {
        val spans = model("x.rs", "@@ -1 +1 @@\n+fn main() {}\n").hunks[0].lines[0].spans
        assertTrue(spans.all { it.rgb != null && it.light != null })
        assertTrue(spans.any { it.rgb != it.light })
        assertEquals(listOf(StyledSpan("a")), model("NOTES", "@@ -1 +1 @@\n+a\n").hunks[0].lines[0].spans)
    }

    /** Twenty numbered lines with lines 2 and 18 replaced: two hunks, too far apart for their context to merge. */
    private fun twoHunks(): Pair<String, String> {
        val before = (1..20).joinToString("") { "line $it\n" }
        return before to before.replace("line 2\n", "line two\n").replace("line 18\n", "line eighteen\n")
    }

    @Test
    fun revertHunkRestoresOnlyThatHunk() {
        val (before, now) = twoHunks()
        assertEquals(2, diffBetween("notes.txt", before, now, SCRIPTED).hunks.size)
        assertEquals(before.replace("line 2\n", "line two\n"), revertHunk(before, now, 1))
        assertEquals(before.replace("line 18\n", "line eighteen\n"), revertHunk(before, now, 0))
    }

    @Test
    fun revertHunkOfAnAddedFileRegion() {
        val now = "a\nadded one\nadded two\nb\n"
        assertEquals("a\nb\n", revertHunk("a\nb\n", now, 0))
        // A file that did not exist at the checkpoint is all one added hunk.
        assertEquals("", revertHunk("", now, 0))
    }

    @Test
    fun revertHunkRefusesAStaleIndex() {
        val (before, now) = twoHunks()
        assertFailsWith<StaleHunkException> { revertHunk(before, now, 2) }
        // Reverted meanwhile: nothing is left to put back.
        assertFailsWith<StaleHunkException> { revertHunk(before, before, 0) }
    }

    @Test
    fun revertHunkKeepsLineEndings() {
        val before = "one\r\ntwo\r\nthree\r\n"
        assertEquals(before, revertHunk(before, "one\r\nTWO\r\nthree\r\nfour", 0))
        assertEquals("a\r\nb\nc\r\n", revertHunk("a\r\nb\nc\r\n", "a\r\nB\nc\r\n", 0))
    }

    @Test
    fun aWordDiffMergesNeighbouringChanges() {
        assertEquals(listOf(WordRange(5, 9)) to listOf(WordRange(5, 10)), wordDiff("keep this", "keep th at"))
    }
}
