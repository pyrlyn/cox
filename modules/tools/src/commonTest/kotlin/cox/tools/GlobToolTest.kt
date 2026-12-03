package cox.tools

import cox.protocol.Concurrency
import cox.protocol.Risk
import cox.protocol.ToolError
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

private fun glob(
    pattern: String,
    query: String? = null,
    limit: Int? = null,
    path: String? = null,
): JsonObject =
    buildJsonObject {
        put("pattern", pattern)
        query?.let { put("query", it) }
        limit?.let { put("limit", it) }
        path?.let { put("path", it) }
    }

class GlobToolTest {
    private val swap = Swap()
    private val tool = GlobTool(swap.files)

    // A deliberate time order, `old.rs` oldest and `new.rs` newest, plus a gitignored file and another extension.
    init {
        swap.file(".gitignore", "ignored.rs\n")
        for (rel in listOf("src/old.rs", "src/auth/handler.rs", "src/new.rs", "src/ignored.rs", "src/notes.md")) {
            swap.file(rel, "fn f() {}")
        }
        val base = 1_000_000_000_000_000_000L
        swap.tree.touch("$ROOT/src/old.rs", base)
        swap.tree.touch("$ROOT/src/auth/handler.rs", base + 100)
        swap.tree.touch("$ROOT/src/new.rs", base + 200)
    }

    private suspend fun run(input: JsonObject): String = tool.output(input, swap.cx()).text

    @Test
    fun globMatchesExtensionAndSortsNewestFirst() =
        runTest {
            val out = run(glob("*.rs"))
            val names = out.lines().map { it.substringAfterLast('/') }
            assertEquals(listOf("new.rs", "handler.rs", "old.rs"), names, out)
        }

    @Test
    fun globHonoursGitignore() = runTest { assertEquals("no files matched", run(glob("ignored.rs"))) }

    @Test
    fun globQueryRanksByFuzzyRelevanceNotMtime() =
        runTest {
            // handler.rs is the oldest but one, so the time order alone would never put it first.
            val out = run(glob("*.rs", query = "authhandler"))
            assertTrue(out.lines().first().endsWith("auth/handler.rs"), "the auth handler should lead: $out")
        }

    @Test
    fun globLimitTruncatesWithACountOfTheRest() =
        runTest {
            val out = run(glob("*.rs", limit = 1))
            assertEquals("$ROOT/src/new.rs\n… 2 more (raise `limit`)", out)
        }

    @Test
    fun globOutsideTheRootIsConfined() =
        runTest {
            assertIs<ToolError.Confined>(tool.failure(glob("*.rs", path = "../.."), swap.cx()))
        }

    @Test
    fun aQueryCountsOnlyThePathsItMatches() =
        runTest {
            val out = tool.output(glob("*.rs", query = "authhandler"), swap.cx())
            assertEquals("$ROOT/src/auth/handler.rs", out.text)
            assertEquals(1, (out.structured as JsonObject).getValue("files").jsonPrimitive.int)
        }

    @Test
    fun aQueryThatMatchesNothingSaysSo() =
        runTest {
            assertEquals("no files matched", run(glob("*.rs", query = "zzqx")))
        }

    @Test
    fun theCountCoversEveryMatchNotOnlyThoseShown() =
        runTest {
            val out = tool.output(glob("*.rs", limit = 1), swap.cx())
            assertEquals(3, (out.structured as JsonObject).getValue("files").jsonPrimitive.int)
        }

    @Test
    fun anInvalidPatternIsAnErrorOutput() =
        runTest {
            val out = tool.output(glob("{unclosed"), swap.cx())
            assertTrue(out.isError)
            assertTrue(out.text.startsWith("invalid glob: "), out.text)
        }

    @Test
    fun aMissingRootIsNotFound() =
        runTest {
            assertEquals(ToolError.NotFound, tool.failure(glob("*", path = "nope"), swap.cx()))
        }

    @Test
    fun aSymlinkIsNeverListed() =
        runTest {
            swap.tree.link("$ROOT/src/outside.rs", "$OUTSIDE/secret.txt")
            assertTrue("outside.rs" !in run(glob("*.rs")))
        }

    @Test
    fun theSpecIsTheArchives() {
        assertEquals("glob", tool.spec.name)
        assertEquals(Risk.READ_ONLY, tool.spec.risk)
        assertEquals(Concurrency.PARALLEL, tool.spec.concurrency)
        assertTrue(tool.spec.description.startsWith("Find files by glob pattern (.gitignore honoured"))
        assertEquals("*", tool.subject(buildJsonObject {}))
    }
}
