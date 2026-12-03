package cox.tools

import cox.protocol.Archive
import cox.protocol.ArchiveId
import cox.protocol.ArchivePut
import cox.protocol.Concurrency
import cox.protocol.Risk
import cox.protocol.StoreError
import cox.protocol.StoreException
import cox.protocol.ToolCx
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
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun write(
    path: String,
    content: String,
): JsonElement =
    buildJsonObject {
        put("path", path)
        put("content", content)
    }

private class RecordingArchive : Archive {
    val puts = ArrayList<ArchivePut>()

    override suspend fun put(put: ArchivePut): ArchiveId {
        puts += put
        return ArchiveId.new()
    }

    override suspend fun get(id: ArchiveId): ByteArray = ByteArray(0)
}

private class FullArchive : Archive {
    override suspend fun put(put: ArchivePut): ArchiveId = throw StoreException(StoreError.NotFound)

    override suspend fun get(id: ArchiveId): ByteArray = ByteArray(0)
}

class WriteToolTest {
    private val swap = Swap()
    private val tree = swap.tree
    private val tool = WriteTool(swap.files)

    private suspend fun refusal(
        path: String,
        cx: ToolCx = swap.cx(),
    ): ToolError = assertFailsWith<ToolException> { tool.writeAt(path, "changed", cx) }.error

    @Test
    fun writeCreatesParentDirsAndNewFile() =
        runTest {
            val out = tool.output(write("a/b/c.txt", "hi\n"), swap.cx())

            assertFalse(out.isError)
            assertEquals("wrote $ROOT/a/b/c.txt (3 bytes)", out.text)
            assertEquals("hi\n", tree.text("$ROOT/a/b/c.txt"))
        }

    @Test
    fun writeCannotMutateAReadOnlyWorkspaceRoot() =
        runTest {
            val main = "/work/main"
            val worktree = "/work/worktree"
            val files = FakeConfinedFiles(FakeTree().dir(main).dir(worktree))
            val readsBoth = Workspace(cwd = worktree, roots = listOf(worktree, main), writableRoots = listOf(worktree))

            val error = WriteTool(files).failure(write("$main/new.txt", "no"), testCx(workspace = readsBoth))

            assertIs<ToolError.Confined>(error)
            assertFailsWith<ToolException> { files.read(listOf(main), "$main/new.txt") }
        }

    @Test
    fun writeRefusesBigExistingFile() =
        runTest {
            val big = "line\n".repeat(201)
            swap.file("big.txt", big)

            val error = tool.failure(write("big.txt", "new"), swap.cx())

            assertEquals(ToolError.Denied("file has 201 lines; use edit or apply_patch"), error)
            assertEquals(big, tree.text("$ROOT/big.txt"))
        }

    @Test
    fun writeReplacesAFileAtTheLineLimit() =
        runTest {
            swap.file("small.txt", "line\n".repeat(200))

            tool.output(write("small.txt", "new"), swap.cx())

            assertEquals("new", tree.text("$ROOT/small.txt"))
        }

    @Test
    fun writeArchivesPreviousContent() =
        runTest {
            swap.file("f.txt", "old\n")
            val archive = RecordingArchive()

            tool.output(write("f.txt", "new\n"), swap.cx(archive))

            assertEquals(1, archive.puts.size)
            assertContentEquals("old\n".encodeToByteArray(), archive.puts[0].bytes)
            assertEquals("write", archive.puts[0].tool)
            assertEquals("$ROOT/f.txt", archive.puts[0].subject)
        }

    @Test
    fun writeChangesNothingWhenThePreviousContentCannotBeArchived() =
        runTest {
            swap.file("f.txt", "old\n")

            val error = tool.failure(write("f.txt", "new\n"), swap.cx(FullArchive()))

            assertEquals(ToolError.Io, error)
            assertEquals("old\n", tree.text("$ROOT/f.txt"))
        }

    @Test
    fun writeRefusesToReplaceAFileThatIsNotText() =
        runTest {
            val notUtf8 = byteArrayOf(0x66, 0xFF.toByte(), 0xFE.toByte())
            tree.put("$ROOT/blob", FakeNode.File(notUtf8))

            val error = tool.failure(write("blob", "text"), swap.cx())

            assertEquals(ToolError.Binary, error)
            assertContentEquals(notUtf8, swap.files.read(listOf(ROOT), "$ROOT/blob"))
        }

    @Test
    fun writeNamesTheFieldAnInputLacks() =
        runTest {
            val noContent = buildJsonObject { put("path", "a.txt") }
            val noPath = buildJsonObject { put("content", "x") }

            assertEquals(ToolError.Denied("missing or non-string \"content\" field"), tool.failure(noContent))
            assertEquals(ToolError.Denied("missing or non-string \"path\" field"), tool.failure(noPath))
        }

    @Test
    fun writeIsAWriteOnThePathItNames() {
        val input = write("src/a.kt", "x")

        assertEquals(Risk.WRITE, tool.spec.risk)
        assertEquals(Concurrency.PARALLEL, tool.spec.concurrency)
        assertEquals("src/a.kt", tool.subject(input))
        assertEquals(listOf("src/a.kt"), tool.touches(input))
        assertTrue("more than 200 lines" in tool.spec.description)
    }

    @Test
    fun rewriteAllPutsBackWhatItReplacedWhenALaterFileFails() =
        runTest {
            val a = swap.file("a.txt", "old a\n")
            // A directory cannot be replaced by a file, so the second rename fails after the first has landed.
            tree.dir("$ROOT/b/inside")
            val rewrites = listOf(Rewrite(a, "old a\n", "new\n"), Rewrite("$ROOT/b", "", "new\n"))

            val failure = assertFailsWith<ToolException> { swap.files.rewriteAll("t", rewrites, swap.cx()) }

            assertEquals(ToolError.Io, failure.error)
            assertEquals("old a\n", tree.text(a))
            assertEquals(emptyList(), tree.list(ROOT).filter { "cox-tmp" in it }, "temp files left")
        }

    @Test
    fun rewriteAllWritesEveryFileAndArchivesWhatEachHeld() =
        runTest {
            val a = swap.file("a.txt", "old a\n")
            val b = swap.file("sub/b.txt", "old b\n")
            val archive = RecordingArchive()

            swap.files.rewriteAll(
                "t",
                listOf(Rewrite(a, "old a\n", "new a\n"), Rewrite(b, "old b\n", "new b\n")),
                swap.cx(archive),
            )

            assertEquals("new a\n", tree.text(a))
            assertEquals("new b\n", tree.text(b))
            assertEquals(listOf("old a\n", "old b\n"), archive.puts.map { it.bytes.decodeToString() })
            assertEquals(listOf<String?>(a, b), archive.puts.map { it.subject })
        }

    @Test
    fun writeRefusesAPathSwappedToASymlinkAfterConfine() =
        runTest {
            swap.file("secret.txt", "mine")
            swap.file("sub/secret.txt", "mine")
            val leaf = swap.confined("secret.txt")
            val nested = swap.confined("sub/secret.txt")
            swap.swapLeaf("secret.txt")
            swap.swapParent("sub")

            for (path in listOf(leaf, nested)) assertIs<ToolError.Confined>(refusal(path), path)

            assertEquals(SECRET, swap.outsideSecret())
        }

    @Test
    fun writeOfANewFileRefusesAParentSwappedToASymlinkAfterConfine() =
        runTest {
            swap.file("sub/keep.txt", "mine")
            val existing = swap.confined("sub/new.txt")
            val missing = swap.confined("deep/x/new.txt")
            swap.swapParent("sub")
            swap.plantParent("deep")

            for (path in listOf(existing, missing)) assertIs<ToolError.Confined>(refusal(path), path)

            // Nothing landed outside: no new file, no created directory, no leftover temp file.
            assertEquals(listOf("secret.txt"), tree.list(OUTSIDE), "outside gained entries")
            assertNull(tree.text("$OUTSIDE/new.txt"))
        }
}
