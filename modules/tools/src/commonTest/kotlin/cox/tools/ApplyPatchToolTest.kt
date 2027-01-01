package cox.tools

import cox.patch.V4a
import cox.protocol.Archive
import cox.protocol.ArchiveId
import cox.protocol.ArchivePut
import cox.protocol.Concurrency
import cox.protocol.Risk
import cox.protocol.ToolError
import cox.protocol.ToolException
import cox.protocol.Workspace
import cox.sandbox.testkit.FakeConfinedFiles
import cox.sandbox.testkit.FakeNode
import cox.sandbox.testkit.FakeTree
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** An archive that keeps every put, in order. */
internal class ArchiveLog : Archive {
    val puts: MutableList<ArchivePut> = ArrayList()

    override suspend fun put(put: ArchivePut): ArchiveId {
        puts += put
        return ArchiveId.new()
    }

    override suspend fun get(id: ArchiveId): ByteArray = ByteArray(0)
}

private fun patch(body: String): JsonElement = buildJsonObject { put("patch", "*** Begin Patch\n$body*** End Patch") }

class ApplyPatchToolTest {
    private val swap = Swap()
    private val tree = swap.tree
    private val tool = ApplyPatchTool(swap.files)

    @Test
    fun v4aRiskEscalatesPastFiveDeletes() {
        val deletes = { n: Int -> patch((0 until n).joinToString("") { "*** Delete File: f$it\n" }) }

        assertEquals(Risk.WRITE, tool.risk(deletes(5)))
        assertEquals(Risk.DESTRUCTIVE, tool.risk(deletes(6)))
        assertEquals(Risk.WRITE, tool.risk(buildJsonObject { put("patch", "not a patch") }), "an unparseable patch")
    }

    @Test
    fun applyPatchSaysWhatItTouches() {
        val input = patch("*** Update File: a.txt\n*** Move to: b.txt\n@@\n-x\n+y\n*** Delete File: c.txt\n")

        assertEquals(listOf("a.txt", "b.txt", "c.txt"), tool.touches(input))
        assertEquals("a.txt, c.txt", tool.subject(input))
        assertNull(tool.touches(buildJsonObject { put("patch", "nope") }))
        assertEquals("", tool.subject(buildJsonObject { put("patch", "nope") }))
        assertEquals(Concurrency.EXCLUSIVE, tool.spec.concurrency)
    }

    @Test
    fun applyPatchAddsUpdatesMovesAndDeletesWithASummaryAndADiff() =
        runTest {
            swap.file("keep.txt", "one\ntwo\n")
            swap.file("old.txt", "moved\n")
            swap.file("gone.txt", "bye\n")
            val archive = ArchiveLog()
            val input =
                patch(
                    "*** Add File: new.txt\n+hello\n" +
                        "*** Update File: keep.txt\n@@\n one\n-two\n+TWO\n" +
                        "*** Update File: old.txt\n*** Move to: dir/moved.txt\n@@\n-moved\n+moved!\n" +
                        "*** Delete File: gone.txt\n",
                )

            val out = tool.output(input, swap.cx(archive))

            assertEquals("D gone.txt\nM keep.txt\nA new.txt\nR old.txt -> dir/moved.txt", out.text)
            assertEquals("hello\n", tree.text("$ROOT/new.txt"))
            assertEquals("one\nTWO\n", tree.text("$ROOT/keep.txt"))
            assertEquals("moved!\n", tree.text("$ROOT/dir/moved.txt"))
            assertNull(tree.text("$ROOT/old.txt"))
            assertNull(tree.text("$ROOT/gone.txt"))
            val unified = out.diff?.unified.orEmpty()
            assertTrue("--- keep.txt\n+++ keep.txt\n@@ -1,2 +1,2 @@\n one\n-two\n+TWO\n" in unified, unified)
            assertTrue("--- old.txt\n+++ dir/moved.txt\n" in unified, unified)
            assertTrue("--- new.txt\n+++ new.txt\n@@ -0,0 +1 @@\n+hello\n" in unified, unified)
            assertEquals(
                setOf("$ROOT/keep.txt" to "one\ntwo\n", "$ROOT/old.txt" to "moved\n", "$ROOT/gone.txt" to "bye\n"),
                archive.puts.map { it.subject to it.bytes.decodeToString() }.toSet(),
            )
            assertTrue(archive.puts.all { it.tool == "apply_patch" })
        }

    @Test
    fun applyPatchWritesNothingWhenAHunkDoesNotMatch() =
        runTest {
            swap.file("a.txt", "a\n")
            swap.file("b.txt", "b\n")
            val input = patch("*** Update File: a.txt\n@@\n-a\n+A\n*** Update File: b.txt\n@@\n-nope\n+B\n")

            assertIs<ToolError.Denied>(tool.failure(input, swap.cx()))

            assertEquals("a\n", tree.text("$ROOT/a.txt"))
            assertEquals("b\n", tree.text("$ROOT/b.txt"))
        }

    @Test
    fun applyPatchPutsBackWhatItChangedWhenALaterWriteFails() =
        runTest {
            swap.file("a.txt", "a\n")
            // A directory cannot be replaced by a file: the add fails after the update has landed.
            tree.dir("$ROOT/b/inside")
            val input = patch("*** Update File: a.txt\n@@\n-a\n+A\n*** Add File: b\n+new\n")

            assertEquals(ToolError.Io, tool.failure(input, swap.cx()))

            assertEquals("a\n", tree.text("$ROOT/a.txt"))
            assertEquals(emptyList(), tree.list(ROOT).filter { "cox-tmp" in it }, "temp files left")
        }

    // Regression: a move target was taken for a new file, so what it held was not archived, and undoing a failed
    // patch removed it instead of putting it back.
    @Test
    fun applyPatchMoveOntoAnExistingFileKeepsWhatItHeld() =
        runTest {
            swap.file("p.txt", "p\n")
            swap.file("q.txt", "q\n")
            val move = "*** Update File: p.txt\n*** Move to: q.txt\n@@\n-p\n+P\n"
            // A directory cannot be replaced by a file: this add fails after the move has landed.
            tree.dir("$ROOT/z/inside")

            assertEquals(ToolError.Io, tool.failure(patch("$move*** Add File: z\n+new\n"), swap.cx()))
            assertEquals("p\n", tree.text("$ROOT/p.txt"))
            assertEquals("q\n", tree.text("$ROOT/q.txt"))

            val archive = ArchiveLog()
            tool.output(patch(move), swap.cx(archive))
            assertEquals("P\n", tree.text("$ROOT/q.txt"))
            assertNull(tree.text("$ROOT/p.txt"))
            assertEquals(
                setOf("$ROOT/p.txt" to "p\n", "$ROOT/q.txt" to "q\n"),
                archive.puts.map { it.subject to it.bytes.decodeToString() }.toSet(),
            )
        }

    // Regression: a file that is not text read as absent, so an add or a move replaced it without a trace.
    @Test
    fun applyPatchRefusesToReplaceAFileThatIsNotText() =
        runTest {
            val binary = byteArrayOf(0x00, 0xFF.toByte(), 0x10)
            tree.put("$ROOT/blob.bin", FakeNode.File(binary))
            swap.file("p.txt", "p\n")
            val patches =
                listOf(
                    "*** Add File: blob.bin\n+text\n",
                    "*** Update File: p.txt\n*** Move to: blob.bin\n@@\n-p\n+P\n",
                )

            for (body in patches) {
                assertEquals(ToolError.Binary, tool.failure(patch(body), swap.cx()), body)
                assertEquals(binary.toList(), swap.files.read(listOf(ROOT), "$ROOT/blob.bin").toList(), body)
            }
            assertEquals("p\n", tree.text("$ROOT/p.txt"))
        }

    // Regression: the engine tells files apart by the path as written, so two spellings of one file, or a move onto
    // a file another op changes, were written twice and the last write won.
    @Test
    fun applyPatchRefusesTwoChangesToOneFile() =
        runTest {
            swap.file("a.txt", "a\nb\n")
            swap.file("p.txt", "p\n")
            val patches =
                listOf(
                    "*** Update File: a.txt\n@@\n-a\n+A\n*** Update File: ./a.txt\n@@\n-b\n+B\n" to "$ROOT/a.txt",
                    "*** Delete File: a.txt\n*** Update File: p.txt\n*** Move to: a.txt\n@@\n-p\n+P\n" to "a.txt",
                    "*** Update File: p.txt\n*** Move to: ./p.txt\n@@\n-p\n+P\n" to "$ROOT/p.txt",
                )

            for ((body, twice) in patches) {
                val error = tool.failure(patch(body), swap.cx())
                assertEquals(ToolError.Denied("patch touches $twice twice"), error, body)
                assertEquals("a\nb\n", tree.text("$ROOT/a.txt"), body)
                assertEquals("p\n", tree.text("$ROOT/p.txt"), body)
            }
        }

    @Test
    fun applyPatchCannotMutateAReadOnlyWorkspaceRoot() =
        runTest {
            val main = "/work/main"
            val worktree = "/work/worktree"
            val files = FakeConfinedFiles(FakeTree().dir(main).dir(worktree))
            val readsBoth = Workspace(cwd = worktree, roots = listOf(worktree, main), writableRoots = listOf(worktree))

            val error =
                ApplyPatchTool(
                    files,
                ).failure(patch("*** Add File: $main/new.txt\n+no\n"), testCx(workspace = readsBoth))

            assertIs<ToolError.Confined>(error)
            assertFailsWith<ToolException> { files.read(listOf(main), "$main/new.txt") }
        }

    @Test
    fun applyPatchRefusesAPathSwappedToASymlinkAfterConfine() =
        runTest {
            swap.file("secret.txt", "mine\n")
            swap.file("sub/secret.txt", "mine\n")
            val resolved = listOf("secret.txt", "sub/secret.txt").associateWith { swap.confined(it) }
            swap.swapLeaf("secret.txt")
            swap.swapParent("sub")

            for (rel in resolved.keys) {
                val parsed = V4a.parse("*** Begin Patch\n*** Update File: $rel\n@@\n-secret\n+changed\n*** End Patch")
                val error = assertFailsWith<ToolException> { tool.applyAt(parsed, resolved, swap.cx()) }.error
                assertIs<ToolError.Confined>(error, rel)
            }
            assertEquals(SECRET, swap.outsideSecret())
        }

    @Test
    fun applyPatchAddFileRefusesAParentSwappedToASymlinkAfterConfine() =
        runTest {
            swap.file("sub/keep.txt", "mine\n")
            val resolved = mapOf("sub/new.txt" to swap.confined("sub/new.txt"))
            swap.swapParent("sub")

            val parsed = V4a.parse("*** Begin Patch\n*** Add File: sub/new.txt\n+changed\n*** End Patch")
            val error = assertFailsWith<ToolException> { tool.applyAt(parsed, resolved, swap.cx()) }.error

            assertIs<ToolError.Confined>(error)
            assertNull(tree.text("$OUTSIDE/new.txt"))
        }
}
