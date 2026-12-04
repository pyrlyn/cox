package cox.tools

import cox.protocol.Archive
import cox.protocol.ArchiveId
import cox.protocol.ArchivePut
import cox.protocol.Concurrency
import cox.protocol.Risk
import cox.protocol.StoreError
import cox.protocol.StoreException
import cox.protocol.ToolError
import cox.protocol.ToolOutput
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

// The archive's `fixtures/grep` tree, with the two files its `.gitignore` lists written beside it as the archive test
// did, and the expected outputs of `fixtures/grep-golden` (paths relative to the root).
private val FIXTURE =
    mapOf(
        ".gitignore" to "ignored.txt\nbuild.log\n",
        "file.txt" to "first line\nsecond line goes deep\nthird line\n",
        "readme.md" to "# fixture\n\nA plain readme with no Rust in it.\nTODO: say something useful.\n",
        "main.rs" to
            "pub fn main() {\n    // TODO: wire up the real entry point\n    let n = 42;\n" +
            "    println!(\"hello {n}\");\n}\n\nfn helper(x: u32) -> u32 {\n    x + 7\n}\n",
        "nested/deep.rs" to
            "pub fn deep() -> &'static str {\n    // TODO: return something less hello-shaped\n" +
            "    \"hello from 13 levels down\"\n}\n",
        "ignored.txt" to "TODO: this file is gitignored and must never appear\n",
        "build.log" to "TODO: build noise, also gitignored\n",
    )

private val GOLDEN =
    mapOf(
        "todo" to
            "main.rs:2:    // TODO: wire up the real entry point\n" +
            "nested/deep.rs:2:    // TODO: return something less hello-shaped\n" +
            "readme.md:4:TODO: say something useful.",
        "fn_space" to
            "main.rs:1:pub fn main() {\nmain.rs:7:fn helper(x: u32) -> u32 {\n" +
            "nested/deep.rs:1:pub fn deep() -> &'static str {",
        "anchored_pub_fn" to "main.rs:1:pub fn main() {\nnested/deep.rs:1:pub fn deep() -> &'static str {",
        "alternation" to
            "file.txt:2:second line goes deep\nmain.rs:4:    println!(\"hello {n}\");\n" +
            "nested/deep.rs:1:pub fn deep() -> &'static str {\n" +
            "nested/deep.rs:2:    // TODO: return something less hello-shaped\n" +
            "nested/deep.rs:3:    \"hello from 13 levels down\"",
        "digit_class" to
            "main.rs:3:    let n = 42;\nmain.rs:7:fn helper(x: u32) -> u32 {\nmain.rs:8:    x + 7\n" +
            "nested/deep.rs:3:    \"hello from 13 levels down\"",
    )

private fun grep(
    pattern: String,
    extra: JsonObject.() -> JsonObject = { this },
): JsonObject =
    buildJsonObject {
        put("pattern", pattern)
        put("path", ".")
    }.extra()

private fun JsonObject.having(
    name: String,
    value: Any,
): JsonObject =
    JsonObject(
        this +
            buildJsonObject {
                when (value) {
                    is Int -> put(name, value)
                    else -> put(name, value.toString())
                }
            },
    )

private class RefusingArchive : Archive {
    override suspend fun put(put: ArchivePut): ArchiveId = throw StoreException(StoreError.Io)

    override suspend fun get(id: ArchiveId): ByteArray = ByteArray(0)
}

class GrepToolTest {
    private val swap = Swap()
    private val tool = GrepTool(swap.files)

    init {
        FIXTURE.forEach { (rel, text) -> swap.file(rel, text) }
    }

    private suspend fun run(input: JsonObject): ToolOutput = tool.output(input, swap.cx())

    private suspend fun assertGolden(
        name: String,
        pattern: String,
    ) {
        val got = run(grep(pattern)).text.trimEnd().replace("$ROOT/", "")
        assertEquals(GOLDEN.getValue(name), got, "pattern $pattern")
    }

    @Test
    fun grepMatchesRgWordTodo() = runTest { assertGolden("todo", "TODO") }

    @Test
    fun grepMatchesRgLiteralFnSpace() = runTest { assertGolden("fn_space", "fn ") }

    @Test
    fun grepMatchesRgAnchoredPubFn() = runTest { assertGolden("anchored_pub_fn", "^pub fn") }

    @Test
    fun grepMatchesRgAlternation() = runTest { assertGolden("alternation", "hello|deep") }

    @Test
    fun grepMatchesRgDigitClass() = runTest { assertGolden("digit_class", "[0-9]+") }

    @Test
    fun grepRespectsGitignore() =
        runTest {
            val text = run(grep("TODO")).text
            assertFalse("ignored.txt" in text || "build.log" in text, "gitignored files leaked into output:\n$text")
        }

    @Test
    fun grepGlobFiltersToMatchingFiles() =
        runTest {
            val text = run(grep("fn") { having("glob", "*.rs") }).text
            assertTrue("main.rs" in text)
            assertFalse("readme.md" in text)
        }

    @Test
    fun grepMaxResultsArchivesAndAppendsTrailer() =
        runTest {
            val archive = MapArchive()
            val out = tool.output(grep("TODO") { having("max_results", 1) }, swap.cx(archive))
            val lines = out.text.lines()
            assertEquals(2, lines.size, out.text)
            assertEquals("$ROOT/main.rs:2:    // TODO: wire up the real entry point", lines[0])
            val trailer = Regex("… 2 more matches; archived as (\\S+)").matchEntire(lines[1])
            val id = assertIs<MatchResult>(trailer, out.text).groupValues[1]
            assertEquals(3, (out.structured as JsonObject).getValue("matches").jsonPrimitive.int)
            val archived = archive.get(ArchiveId(id)).decodeToString()
            assertEquals(3, archived.lines().size, archived)
        }

    @Test
    fun grepContextIncludesSurroundingLines() =
        runTest {
            val text = run(grep("deep") { having("context", 1).having("glob", "file.txt") }).text
            assertEquals(
                "$ROOT/file.txt-1-first line\n$ROOT/file.txt:2:second line goes deep\n$ROOT/file.txt-3-third line",
                text,
            )
        }

    @Test
    fun noMatchIsATextNotAFailure() =
        runTest {
            val out = run(grep("zzz-nothing"))
            val want = ToolOutput("no matches", isError = false, structured = buildJsonObject { put("matches", 0) })
            assertEquals(want, out)
        }

    @Test
    fun anInvalidRegexIsAnErrorOutput() =
        runTest {
            val out = run(grep("(unclosed"))
            assertTrue(out.isError)
            assertTrue(out.text.startsWith("invalid pattern: "), out.text)
        }

    @Test
    fun anInvalidGlobIsAnErrorOutput() =
        runTest {
            val out = run(grep("x") { having("glob", "[unclosed") })
            assertTrue(out.isError)
            assertTrue(out.text.startsWith("invalid glob: "), out.text)
        }

    @Test
    fun aFileCanBeTheRoot() =
        runTest {
            val text = run(grep("TODO") { having("path", "main.rs") }).text
            assertEquals("$ROOT/main.rs:2:    // TODO: wire up the real entry point", text)
        }

    @Test
    fun aMissingRootIsNotFound() =
        runTest {
            assertEquals(ToolError.NotFound, tool.failure(grep("x") { having("path", "nope") }, swap.cx()))
        }

    @Test
    fun aRootOutsideTheWorkspaceIsConfined() =
        runTest {
            assertIs<ToolError.Confined>(tool.failure(grep("x") { having("path", "../outside") }, swap.cx()))
        }

    @Test
    fun aSubdirectoryRootStillHonoursTheGitignoreAboveIt() =
        runTest {
            swap.file("nested/ignored.txt", "TODO: hidden by the root .gitignore\n")
            val text = run(grep("TODO") { having("path", "nested") }).text
            assertEquals("$ROOT/nested/deep.rs:2:    // TODO: return something less hello-shaped", text)
        }

    @Test
    fun aSymlinkToAFileOutsideIsNeverFollowed() =
        runTest {
            swap.file("leak.txt", "nothing here")
            swap.swapLeaf("leak.txt")
            val text = run(grep(SECRET)).text
            assertEquals("no matches", text)
        }

    @Test
    fun aRootThatLeadsOutsideIsRefused() =
        runTest {
            swap.file("sub/a.txt", "x")
            val root = swap.confined("sub")
            swap.swapParent("sub")
            val failure = tool.failure(grep("x") { having("path", root) }, swap.cx())
            assertIs<ToolError.Confined>(failure)
        }

    @Test
    fun anArchiveThatCannotStoreIsAnIoError() =
        runTest {
            val failure = tool.failure(grep("TODO") { having("max_results", 1) }, swap.cx(RefusingArchive()))
            assertEquals(ToolError.Io, failure)
        }

    @Test
    fun aNegativeCountIsRefused() =
        runTest {
            assertIs<ToolError.Denied>(tool.failure(grep("x") { having("context", -1) }, swap.cx()))
        }

    @Test
    fun theSpecIsTheArchives() {
        assertEquals("grep", tool.spec.name)
        assertEquals(Risk.READ_ONLY, tool.spec.risk)
        assertEquals(Concurrency.PARALLEL, tool.spec.concurrency)
        assertTrue(tool.spec.description.startsWith("Search file contents with a regular expression (ripgrep"))
        assertEquals(".", tool.subject(buildJsonObject { put("pattern", "x") }))
    }
}
