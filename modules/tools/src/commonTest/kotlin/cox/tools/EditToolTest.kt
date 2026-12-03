package cox.tools

import cox.protocol.Concurrency
import cox.protocol.Risk
import cox.protocol.ToolError
import cox.protocol.ToolException
import cox.protocol.Workspace
import cox.sandbox.testkit.FakeConfinedFiles
import cox.sandbox.testkit.FakeTree
import cox.syntax.Outlines
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

private fun edit(
    old: String,
    new: String,
    replaceAll: Boolean = false,
    path: String = "f.txt",
): JsonElement =
    buildJsonObject {
        put("path", path)
        put("old", old)
        put("new", new)
        if (replaceAll) put("replace_all", true)
    }

private fun op(
    kind: String,
    anchor: String,
    content: String,
): JsonObject =
    buildJsonObject {
        put("op", kind)
        put("anchor", anchor)
        put("content", content)
    }

private fun anchored(
    vararg ops: JsonObject,
    path: String = "f.txt",
): JsonElement =
    buildJsonObject {
        put("path", path)
        put("ops", buildJsonArray { ops.forEach { add(it) } })
    }

class EditToolTest {
    private val swap = Swap()
    private val tree = swap.tree
    private val tool = EditTool(swap.files)
    private val reader = ReadTool(swap.files, Outlines(parser = null))
    private val file = "$ROOT/f.txt"

    private fun fixture(content: String) {
        swap.file("f.txt", content)
    }

    /** The `N:abc` anchor `read` prints for line [n]. */
    private suspend fun anchorOf(n: Int): String =
        reader
            .output(read("f.txt", "anchors" to true), swap.cx())
            .text
            .lines()
            .first { it.startsWith("$n:") }
            .substringBefore('→')

    @Test
    fun editReplacesUniqueExactMatch() =
        runTest {
            fixture("hello world\n")

            val out = tool.output(edit("world", "there"), swap.cx())

            assertEquals("hello there\n", tree.text(file))
            assertEquals("edited $file", out.text)
            assertEquals("--- $file\n+++ $file\n@@ -1 +1 @@\n-hello world\n+hello there\n", out.diff?.unified)
            assertEquals(file, out.diff?.path)
        }

    @Test
    fun editNotFoundReportsClosestLines() =
        runTest {
            fixture("alpha\nbeta\ngamma\n")

            val why = assertIs<ToolError.Denied>(tool.failure(edit("betaa", "x"), swap.cx())).why

            assertTrue("Closest lines" in why, why)
            assertTrue(why.startsWith("old_string not found. Closest lines:\n2: beta\n"), why)
        }

    @Test
    fun editKeepsCrlfEndsAndArchivesWhatTheFileHeld() =
        runTest {
            fixture("a\r\nb\r\n")
            val archive = ArchiveLog()

            tool.output(edit("b", "c"), swap.cx(archive))

            assertEquals("a\r\nc\r\n", tree.text(file))
            assertEquals(listOf("edit" to file), archive.puts.map { it.tool to it.subject })
            assertEquals(
                "a\r\nb\r\n",
                archive.puts
                    .single()
                    .bytes
                    .decodeToString(),
            )
        }

    @Test
    fun editCannotMutateAReadOnlyWorkspaceRoot() =
        runTest {
            val main = "/work/main"
            val worktree = "/work/worktree"
            val files = FakeConfinedFiles(FakeTree().dir(worktree).file("$main/f.txt", "old"))
            val readsBoth = Workspace(cwd = worktree, roots = listOf(worktree, main), writableRoots = listOf(worktree))

            val error = EditTool(files).failure(edit("old", "new", path = "$main/f.txt"), testCx(workspace = readsBoth))

            assertIs<ToolError.Confined>(error)
            assertEquals("old", files.read(listOf(main), "$main/f.txt").decodeToString())
        }

    // Replacing a unique marker and then replacing it back leaves the bytes as they were: what makes an edit
    // undoable, and what breaks first if the splice mishandles a final newline or a line end.
    @Test
    fun editThenReverseEditIsIdentity() =
        runTest {
            val random = Random(seed = 7)
            repeat(200) {
                // An alphabet that cannot spell either marker, so each occurs exactly once.
                val lines =
                    MutableList(random.nextInt(0, 8)) {
                        (0 until random.nextInt(0, 7)).map { "abc "[random.nextInt(4)] }.joinToString("")
                    }
                lines.add(random.nextInt(0, lines.size + 1), "MARKER_ONE")
                val content = lines.joinToString("\n") + if (random.nextBoolean()) "\n" else ""
                fixture(content)

                tool.output(edit("MARKER_ONE", "MARKER_TWO"), swap.cx())
                assertNotEquals(content, tree.text(file), "the edit did nothing")
                tool.output(edit("MARKER_TWO", "MARKER_ONE"), swap.cx())

                assertEquals(content, tree.text(file))
            }
        }

    // Two identical candidates are refused, not resolved to the first, and the lines are named so `old` can narrow.
    @Test
    fun editAmbiguousMatchIsRejected() =
        runTest {
            fixture("alpha\ntarget\nbeta\ntarget\ngamma\n")

            assertEquals(ToolError.Ambiguous(listOf("2", "4")), tool.failure(edit("target", "replaced"), swap.cx()))
            assertEquals("alpha\ntarget\nbeta\ntarget\ngamma\n", tree.text(file))
        }

    // Interior runs and trailing space are forgiven; leading indentation collapses to one space rather than
    // vanishing, so `old` must still be indented, just not by the right amount. `new` goes in verbatim.
    @Test
    fun editFallsBackToWhitespaceInsensitiveMatch() =
        runTest {
            fixture("fn main() {\n    let  x\t= 1;  \n}\n")

            tool.output(edit(" let x = 1;", "    let x = 2;"), swap.cx())

            assertEquals("fn main() {\n    let x = 2;\n}\n", tree.text(file))
        }

    // Without indentation and with different interior whitespace only the fallback could match, and there the
    // file's indent is one space that an unindented `old` cannot equal.
    @Test
    fun editFallbackDoesNotForgiveMissingIndentation() =
        runTest {
            fixture("fn main() {\n    let  x = 1;\n}\n")

            val error = tool.failure(edit("let x = 1;", "let x = 2;"), swap.cx())

            assertTrue(assertIs<ToolError.Denied>(error).why.startsWith("old_string not found"))
        }

    // Overlapping fallback windows once made the splice run past the shrunk text; a window inside the one kept
    // before it is dropped. Every line has a trailing space, so only the fallback matches.
    @Test
    fun editReplaceAllOverlappingFallbackWindowsDoNotPanic() =
        runTest {
            fixture("AAA \nAAA  \nAAA \n")

            tool.output(edit("AAA\nAAA", "B", replaceAll = true), swap.cx())

            assertEquals("B\nAAA \n", tree.text(file))
        }

    @Test
    fun editReadWithoutAnchorsIsUnchanged() =
        runTest {
            fixture("a\nb\n")

            val text = reader.output(read("f.txt"), swap.cx()).text

            assertTrue(text.startsWith("1\ta\n2\tb"), text)
        }

    @Test
    fun editAnchorSurvivesAnIndentOnlyChange() =
        runTest {
            fixture("fn f() {\n    let x = 1;\n}\n")
            val anchor = anchorOf(2)
            fixture("fn f() {\n        let  x = 1;\n}\n")

            tool.output(anchored(op("replace", anchor, "    let x = 2;")), swap.cx())

            assertEquals("fn f() {\n    let x = 2;\n}\n", tree.text(file))
        }

    @Test
    fun editStaleAnchorNamesTheFreshOneAndChangesNothing() =
        runTest {
            fixture("one\ntwo\nthree\nfour\n")
            val stale = anchorOf(2)
            fixture("one\nTWO changed\nthree\nfour\n")
            val fresh = anchorOf(2)
            assertNotEquals(stale, fresh)

            val input = anchored(op("replace", anchorOf(1), "uno"), op("replace", stale, "dos"))
            val why = assertIs<ToolError.Denied>(tool.failure(input, swap.cx())).why

            assertTrue("stale" in why, why)
            assertTrue("$fresh→TWO changed" in why, why)
            assertTrue("three" in why, "neighbours shown: $why")
            assertEquals("one\nTWO changed\nthree\nfour\n", tree.text(file))
        }

    @Test
    fun editTwoAnchoredOpsApplyBottomUp() =
        runTest {
            fixture("a\nb\nc\nd\n")

            tool.output(anchored(op("insert_after", anchorOf(1), "a2\na3"), op("replace", anchorOf(3), "C")), swap.cx())

            assertEquals("a\na2\na3\nb\nC\nd\n", tree.text(file))
        }

    @Test
    fun editAnchoredOpsKeepCrlfAndMissingFinalNewline() =
        runTest {
            fixture("a\r\nb")

            tool.output(anchored(op("insert_after", anchorOf(2), "c")), swap.cx())

            assertEquals("a\r\nb\r\nc", tree.text(file))
        }

    @Test
    fun editAnchoredPathOutsideTheWorkspaceIsConfined() =
        runTest {
            fixture("a\n")

            val error = tool.failure(anchored(op("replace", "1:aaa", "x"), path = "../escape.txt"), swap.cx())

            assertIs<ToolError.Confined>(error)
        }

    @Test
    fun editRejectsOpsMixedWithOldString() =
        runTest {
            fixture("a\n")
            val input =
                buildJsonObject {
                    put("path", "f.txt")
                    put("old", "a")
                    put("new", "b")
                    putJsonArray("ops") { add(op("replace", anchorOf(1), "x")) }
                }

            assertIs<ToolError.Denied>(tool.failure(input, swap.cx()))
            assertEquals("a\n", tree.text(file))
        }

    @Test
    fun editNamesWhatIsWrongWithMalformedOps() =
        runTest {
            fixture("a\n")
            val unknown = anchored(op("delete", "1:aaa", ""))
            val notAList =
                buildJsonObject {
                    put("path", "f.txt")
                    put("ops", "1:aaa")
                }

            assertEquals(
                ToolError.Denied("invalid ops: unknown variant `delete`, expected `replace` or `insert_after`"),
                tool.failure(unknown, swap.cx()),
            )
            assertTrue(assertIs<ToolError.Denied>(tool.failure(notAList, swap.cx())).why.startsWith("invalid ops: "))
        }

    @Test
    fun editRefusesAFileThatIsNotText() =
        runTest {
            swap.tree.put(
                file,
                cox.sandbox.testkit.FakeNode
                    .File(byteArrayOf(0x61, 0, 0x62)),
            )

            assertEquals(ToolError.Binary, tool.failure(edit("a", "b"), swap.cx()))
        }

    @Test
    fun editIsAParallelWriteOnThePathItNames() {
        assertEquals(Risk.WRITE, tool.spec.risk)
        assertEquals(Concurrency.PARALLEL, tool.spec.concurrency)
        assertEquals(listOf("src/a.kt"), tool.touches(edit("x", "y", path = "src/a.kt")))
    }

    @Test
    fun editRefusesAPathSwappedToASymlinkAfterConfine() =
        runTest {
            swap.file("secret.txt", "mine")
            swap.file("sub/secret.txt", "mine")
            val leaf = swap.confined("secret.txt")
            val nested = swap.confined("sub/secret.txt")
            swap.swapLeaf("secret.txt")
            swap.swapParent("sub")

            val mode = EditMode.Text("secret", "changed", replaceAll = false)
            for (path in listOf(leaf, nested)) {
                val error = assertFailsWith<ToolException> { tool.editAt(path, mode, swap.cx()) }.error
                assertIs<ToolError.Confined>(error, path)
            }
            assertEquals(SECRET, swap.outsideSecret())
        }
}
