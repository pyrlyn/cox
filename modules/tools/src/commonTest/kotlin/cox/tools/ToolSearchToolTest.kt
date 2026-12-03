package cox.tools

import cox.protocol.Concurrency
import cox.protocol.Risk
import cox.protocol.ToolError
import cox.protocol.ToolSpec
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private fun spec(
    name: String,
    description: String,
    deferred: Boolean,
): ToolSpec =
    ToolSpec(
        name = name,
        description = description,
        inputSchema = buildJsonObject { put("type", "object") },
        deferred = deferred,
        risk = Risk.READ_ONLY,
        concurrency = Concurrency.PARALLEL,
    )

private fun index(): ToolSearchTool =
    ToolSearchTool(
        listOf(
            spec("read", "read a file", false),
            spec("mcp__github__create_issue", "Create a GitHub issue in a repository", true),
            spec("mcp__github__list_issues", "List GitHub issues", true),
            spec("web_fetch", "Fetch a web page as readable text", true),
            spec("ask_user", "Ask the user a question", true),
            spec("mcp__db__query", "Run a SQL query against the database", true),
            spec("mcp__db__tables", "List database tables", true),
            spec("mcp__slack__post", "Post a Slack message", true),
        ),
    )

private fun query(
    text: String,
    detail: String? = null,
): JsonElement =
    buildJsonObject {
        put("query", text)
        if (detail != null) put("detail", detail)
    }

private val SLACK_ONLY: JsonElement = buildJsonObject { putJsonArray("discovered") { add("mcp__slack__post") } }

class ToolSearchToolTest {
    @Test
    fun toolSearchRanksTheMatchingDeferredToolFirst() {
        val idx = index()
        val hits = idx.search("create a github issue")

        assertEquals("mcp__github__create_issue", hits[0].name)
        assertTrue(hits.all { it.deferred }, "core tools are never returned")
        assertEquals("web_fetch", idx.search("fetch web page")[0].name)
    }

    @Test
    fun toolSearchReturnsAtMostFiveAndNothingForNoMatch() {
        val idx = ToolSearchTool((0 until 9).map { spec("t$it", "widget maker", true) })

        assertEquals(MAX_HITS, idx.search("widget").size)
        assertEquals(listOf("t0", "t1", "t2", "t3", "t4"), idx.search("widget").map { it.name })
        assertTrue(index().search("kubernetes").isEmpty())
    }

    @Test
    fun toolSearchReportsDiscoveredNamesInStructuredOutput() =
        runTest {
            val out = index().output(query("slack"))

            assertEquals(SLACK_ONLY, out.structured)
            assertTrue("\"name\": \"mcp__slack__post\"" in out.text)
            assertFalse("input_schema" in out.text)
        }

    @Test
    fun toolSearchSummaryOmitsInputSchema() =
        runTest {
            val summary = index().output(query("slack", "summary"))
            assertFalse("input_schema" in summary.text, summary.text)
            assertTrue("\"description\"" in summary.text)
            assertEquals(SLACK_ONLY, summary.structured)

            val full = index().output(query("slack", "full"))
            assertTrue("input_schema" in full.text, full.text)
            assertEquals(SLACK_ONLY, full.structured)
        }

    @Test
    fun toolSearchPrintsTheHitsAsTwoSpacePrettyJson() =
        runTest {
            val out = index().output(query("slack"))

            assertEquals(
                "[\n  {\n    \"name\": \"mcp__slack__post\",\n    \"description\": \"Post a Slack message\"\n  }\n]",
                out.text,
            )
        }

    @Test
    fun toolSearchSaysSoWhenNothingMatches() =
        runTest {
            val out = index().output(query("kubernetes"))

            assertEquals("no deferred tool matches \"kubernetes\"", out.text)
            assertEquals(buildJsonObject { put("discovered", JsonArray(emptyList())) }, out.structured)
        }

    @Test
    fun toolSearchRejectsABadDetailAndAMissingQuery() =
        runTest {
            assertEquals(
                ToolError.Denied("detail must be \"summary\" or \"full\", not \"verbose\""),
                index().failure(query("slack", "verbose")),
            )
            val numeric =
                buildJsonObject {
                    put("query", "slack")
                    put("detail", JsonPrimitive(3))
                }
            assertEquals(ToolError.Denied("detail must be \"summary\" or \"full\", not 3"), index().failure(numeric))
            assertEquals(
                ToolError.Denied("missing or non-string \"query\" field"),
                index().failure(buildJsonObject {}),
            )
        }

    @Test
    fun tokensSplitOnEveryNonAlphanumericRunAndLowercase() {
        assertEquals(listOf("mcp", "github", "create", "issue"), tokens("mcp__github__create_issue"))
        assertEquals(listOf("web", "fetch", "2"), tokens("  Web-FETCH 2!"))
        assertTrue(tokens("--").isEmpty())
    }
}
