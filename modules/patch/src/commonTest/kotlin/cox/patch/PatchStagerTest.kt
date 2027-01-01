package cox.patch

import cox.protocol.ToolError
import cox.protocol.ToolException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PatchStagerTest {
    private fun staged(
        before: Map<String, String>,
        src: String,
    ): List<Change> = V4a.stage(V4a.parse(src), before)

    private fun after(
        before: Map<String, String>,
        src: String,
    ): String = staged(before, src)[0].after.orEmpty()

    private fun error(
        before: Map<String, String>,
        src: String,
    ): ToolError = assertFailsWith<ToolException> { staged(before, src) }.error

    private fun update(
        file: String,
        body: String,
    ) = "*** Begin Patch\n*** Update File: a.rs\n$body\n*** End Patch".let { it to mapOf("a.rs" to file) }

    @Test
    fun appliesAnExactHunk() {
        val out =
            after(
                mapOf("a.rs" to "one\ntwo\nthree\n"),
                "*** Begin Patch\n*** Update File: a.rs\n@@\n one\n-two\n+TWO\n three\n*** End Patch",
            )
        assertEquals("one\nTWO\nthree\n", out)
    }

    @Test
    fun fallsBackThroughTheThreeMatchLevels() {
        // Level 2: the file has trailing whitespace the model did not copy.
        val (patch, files) = update("let x = 1;   \n", "@@\n-let x = 1;\n+let x = 2;")
        assertEquals("let x = 2;\n", after(files, patch))

        // Level 3: interior whitespace differs too.
        val (patch3, files3) = update("let    x  =  1;\n", "@@\n-let x = 1;\n+let x = 2;")
        assertEquals("let x = 2;\n", after(files3, patch3))
    }

    @Test
    fun ambiguousHunkNamesTheHunkAndTheLines() {
        val denied =
            assertIs<ToolError.Denied>(
                error(
                    mapOf("a.rs" to "dup\nmid\ndup\n"),
                    "*** Begin Patch\n*** Update File: a.rs\n@@\n-dup\n+one\n*** End Patch",
                ),
            )
        assertEquals("hunk 1 matches 2 places (lines 1, 3); add context to make it unique", denied.why)
    }

    @Test
    fun contextDisambiguatesARepeatedSnippet() {
        val out =
            after(
                mapOf("a.rs" to "fn a() {\n  x\n}\nfn b() {\n  x\n}\n"),
                "*** Begin Patch\n*** Update File: a.rs\n@@ fn b() {\n-  x\n+  y\n*** End Patch",
            )
        assertEquals("fn a() {\n  x\n}\nfn b() {\n  y\n}\n", out)
    }

    @Test
    fun endOfFileAnchorsToTheTail() {
        val out =
            after(
                mapOf("a.rs" to "x\nlast\n"),
                "*** Begin Patch\n*** Update File: a.rs\n@@\n last\n+added\n*** End of File\n*** End Patch",
            )
        assertEquals("x\nlast\nadded\n", out)
    }

    @Test
    fun endOfFileAlsoMatchesAFileWithoutAFinalNewline() {
        val out =
            after(
                mapOf("a.rs" to "x\nlast"),
                "*** Begin Patch\n*** Update File: a.rs\n@@\n last\n+added\n*** End of File\n*** End Patch",
            )
        assertEquals("x\nlast\nadded", out)
    }

    @Test
    fun aHunkWithOnlyAddedLinesGoesToTheEndOfTheFile() {
        for ((file, expected) in listOf("x\ny\n" to "x\ny\nnew\n", "x\ny" to "x\ny\nnew", "" to "new\n")) {
            val (patch, files) = update(file, "@@\n+new")
            assertEquals(expected, after(files, patch))
        }

        val (patch, files) = update("x\ny\n", "@@\n-x\n+X\n@@\n+new")
        assertEquals("X\ny\nnew\n", after(files, patch), "after an earlier hunk")
    }

    @Test
    fun aHunkWithOnlyAddedLinesUnderAHeaderSaysWhatToAdd() {
        val (patch, files) = update("fn a() {\n}\n", "@@ fn a() {\n+  new")
        assertEquals(
            "hunk 1 has only `+` lines: add the unchanged lines around them, or drop the `@@` header to add them at " +
                "the end of the file",
            assertIs<ToolError.Denied>(error(files, patch)).why,
        )
    }

    @Test
    fun endOfFileThatDoesNotMatchTheTailIsRefused() {
        val denied =
            assertIs<ToolError.Denied>(
                error(
                    mapOf("a.rs" to "last\nx\n"),
                    "*** Begin Patch\n*** Update File: a.rs\n@@\n last\n+added\n*** End of File\n*** End Patch",
                ),
            )
        assertEquals("hunk 1 does not match the end of the file", denied.why)
    }

    @Test
    fun aFailingHunkStagesNothing() {
        val denied =
            assertIs<ToolError.Denied>(
                error(
                    mapOf("a.rs" to "ok\n", "b.rs" to "ok\n"),
                    "*** Begin Patch\n*** Delete File: a.rs\n*** Update File: b.rs\n@@\n-absent\n+x\n*** End Patch",
                ),
            )
        assertEquals("hunk 1 does not match the file; re-read it and rebuild the hunk", denied.why)
    }

    @Test
    fun aHunkLongerThanTheFileIsRefused() {
        val denied =
            assertIs<ToolError.Denied>(
                error(
                    mapOf("a.rs" to "x"),
                    "*** Begin Patch\n*** Update File: a.rs\n@@\n-a\n-b\n-c\n*** End Patch",
                ),
            )
        assertEquals("hunk 1 is longer than the remaining file", denied.why)
    }

    @Test
    fun laterHunksAreLocatedAfterEarlierOnes() {
        val out =
            after(
                mapOf("a.rs" to "a\nx\nb\nx\n"),
                "*** Begin Patch\n*** Update File: a.rs\n@@\n a\n-x\n+1\n@@\n-x\n+2\n*** End Patch",
            )
        assertEquals("a\n1\nb\n2\n", out)
    }

    @Test
    fun moveReportsBothPaths() {
        val changes =
            staged(
                mapOf("a.rs" to "x\n"),
                "*** Begin Patch\n*** Update File: a.rs\n*** Move to: b.rs\n@@\n-x\n+y\n*** End Patch",
            )
        assertEquals("b.rs", changes[0].path)
        assertEquals("a.rs", changes[0].from)
        assertEquals(ChangeStatus.Renamed, changes[0].status)
        assertEquals('R', changes[0].status.code)
    }

    @Test
    fun addRefusesToClobberAndDeleteNeedsTheFile() {
        assertIs<ToolError.Denied>(
            error(mapOf("a.rs" to "x\n"), "*** Begin Patch\n*** Add File: a.rs\n+y\n*** End Patch"),
            "adding over an existing file must be refused",
        )
        assertEquals(
            ToolError.NotFound,
            error(emptyMap(), "*** Begin Patch\n*** Delete File: gone.rs\n*** End Patch"),
        )
    }

    @Test
    fun addEndsTheFileWithANewlineExceptWhenEmpty() {
        val changes =
            staged(emptyMap(), "*** Begin Patch\n*** Add File: a\n+x\n+\n*** Add File: b\n*** End Patch")
        assertEquals("x\n\n", changes[0].after)
        assertEquals("", changes[1].after)
        assertNull(changes[0].before)
        assertEquals(ChangeStatus.Added, changes[0].status)
    }

    @Test
    fun deleteKeepsTheOldContentAndReportsDeleted() {
        val change = staged(mapOf("a" to "x\n"), "*** Begin Patch\n*** Delete File: a\n*** End Patch").single()
        assertEquals("x\n", change.before)
        assertNull(change.after)
        assertEquals(ChangeStatus.Deleted, change.status)
    }

    @Test
    fun touchingOnePathTwiceIsRefused() {
        val denied =
            assertIs<ToolError.Denied>(
                error(mapOf("a" to "x\n"), "*** Begin Patch\n*** Delete File: a\n*** Delete File: a\n*** End Patch"),
            )
        assertEquals("patch touches a twice", denied.why)
    }

    @Test
    fun aMoveOntoAPathOfAnotherOpIsRefused() {
        val files = mapOf("a" to "x\n", "b" to "x\n", "c" to "x\n")
        val moveToB = "*** Update File: a\n*** Move to: b\n@@\n-x\n+y\n"
        for (other in listOf(
            "*** Delete File: b\n",
            "*** Update File: b\n@@\n-x\n+z\n",
            "*** Update File: b\n*** Move to: d\n@@\n-x\n+z\n",
            "*** Update File: c\n*** Move to: b\n@@\n-x\n+z\n",
        )) {
            for (body in listOf(moveToB + other, other + moveToB)) {
                val denied = assertIs<ToolError.Denied>(error(files, "*** Begin Patch\n$body*** End Patch"), body)
                assertEquals("patch touches b twice", denied.why, body)
            }
        }
    }

    @Test
    fun changesComeBackSortedByPath() {
        val changes =
            staged(emptyMap(), "*** Begin Patch\n*** Add File: b\n+1\n*** Add File: a\n+2\n*** End Patch")
        assertEquals(listOf("a", "b"), changes.map { it.path })
    }

    @Test
    fun crlfFilesKeepTheirLineEndingsThroughALooseMatch() {
        val (patch, files) = update("one\r\ntwo\r\n", "@@\n-two\n+TWO")
        assertEquals("one\r\nTWO\n", after(files, patch))
    }

    @Test
    fun aReaderThatRefusesAFileAbortsStaging() {
        val patch = V4a.parse("*** Begin Patch\n*** Delete File: a\n*** End Patch")
        val refused = ToolError.Confined("a", "/root")
        val thrown = assertFailsWith<ToolException> { V4a.stage(patch) { throw ToolException(refused) } }
        assertEquals(refused, thrown.error)
    }

    @Test
    fun deleteCountDrivesTheRiskThreshold() {
        fun deletes(n: Int) = V4a.parse("*** Begin Patch\n" + "*** Delete File: f\n".repeat(n) + "*** End Patch")
        assertEquals(6, deletes(6).deletes)
        assertTrue(deletes(0).ops.isEmpty())
    }
}
