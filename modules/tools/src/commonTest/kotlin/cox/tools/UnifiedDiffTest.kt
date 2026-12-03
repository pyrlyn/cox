package cox.tools

import kotlin.test.Test
import kotlin.test.assertEquals

class UnifiedDiffTest {
    @Test
    fun aChangedLineGetsThreeLinesOfContextAndAGnuHeader() {
        assertEquals(
            "--- f\n+++ f\n@@ -1,3 +1,3 @@\n a\n-b\n+B\n c\n",
            unifiedDiff("a\nb\nc\n", "a\nB\nc\n", "f", "f"),
        )
    }

    @Test
    fun equalTextsHaveNoDiffAtAll() {
        assertEquals("", unifiedDiff("same\n", "same\n", "f", "f"))
    }

    @Test
    fun aNewFileCountsFromLineZeroAndASingleLineDropsItsCount() {
        assertEquals("--- old\n+++ new\n@@ -0,0 +1 @@\n+x\n", unifiedDiff("", "x\n", "old", "new"))
        assertEquals("--- p\n+++ p\n@@ -1,2 +0,0 @@\n-x\n-y\n", unifiedDiff("x\ny\n", "", "p", "p"))
    }

    @Test
    fun aLastLineWithoutANewlineIsMarked() {
        assertEquals(
            "--- p\n+++ p\n@@ -1 +1 @@\n-a\n\\ No newline at end of file\n+b\n\\ No newline at end of file\n",
            unifiedDiff("a", "b", "p", "p"),
        )
        assertEquals(
            "--- p\n+++ p\n@@ -1 +1 @@\n-a\n\\ No newline at end of file\n+a\n",
            unifiedDiff("a", "a\n", "p", "p"),
        )
    }

    @Test
    fun changesFarApartGetHunksOfTheirOwnAndCloseOnesShareOne() {
        val before = (1..20).joinToString("") { "$it\n" }
        val far = before.replace("\n2\n", "\ntwo\n").replace("\n18\n", "\neighteen\n")
        val headers = unifiedDiff(before, far, "p", "p").lines().filter { it.startsWith("@@") }
        assertEquals(listOf("@@ -1,5 +1,5 @@", "@@ -15,6 +15,6 @@"), headers)

        val close = before.replace("\n3\n", "\nthree\n").replace("\n9\n", "\nnine\n")
        val shared = unifiedDiff(before, close, "p", "p").lines().filter { it.startsWith("@@") }
        assertEquals(listOf("@@ -1,12 +1,12 @@"), shared)
    }

    @Test
    fun similarityIsTwiceTheSharedCharactersOverTheTotal() {
        assertEquals(1.0, similarity("", ""))
        assertEquals(1.0, similarity("abcd", "abcd"))
        assertEquals(0.0, similarity("ab", "cd"))
        assertEquals(8.0 / 9, similarity("betaa", "beta"))
    }
}
