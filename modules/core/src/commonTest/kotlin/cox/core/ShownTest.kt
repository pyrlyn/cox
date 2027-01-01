package cox.core

import cox.protocol.Concurrency
import cox.protocol.Config
import cox.protocol.ContextConfig
import cox.protocol.Event
import cox.protocol.PermissionsConfig
import cox.protocol.Risk
import cox.protocol.Submission
import cox.protocol.Tool
import cox.protocol.ToolCx
import cox.protocol.ToolOutput
import cox.protocol.ToolResult
import cox.protocol.ToolSpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val LONG = "a listing long enough that a pointer to it is shorter than the listing is when it comes again"

/** Read-only; answers with whatever [now] holds, as a file another process may change does. */
private class Listing(
    override val spec: ToolSpec = stubSpec("list", "a stub", Risk.READ_ONLY, Concurrency.PARALLEL),
    var now: String = LONG,
) : Tool {
    override fun subject(input: JsonElement): String = "src"

    override suspend fun call(
        input: JsonElement,
        cx: ToolCx,
    ): ToolOutput = ToolOutput(now, isError = false)
}

/** What a request carries of a tool result: the cut, and the pointer for a repeated read (the archive's D6a, D6b). */
class ShownTest {
    private fun limited(context: ContextConfig): Config =
        testConfig().copy(context = context, permissions = PermissionsConfig(allow = listOf("touch", "shell")))

    private fun calls(vararg names: String): String =
        names.joinToString(",", """{"turn":[""", """,{"text":"done"}]}""") { name ->
            """{"tool_calls":[{"name":"$name","input":{"path":"src/a","cmd":"make"}}]}"""
        }

    private val oneReadPerTurn =
        List(2) { """{"tool_calls":[{"name":"list","input":{}}]},{"text":"done"}""" }
            .joinToString(",", """{"turn":[""", "]}")

    private suspend fun CoroutineScope.shown(
        script: String,
        tools: List<Tool> = STUB_TOOLS + Listing(),
        context: ContextConfig = ContextConfig(),
    ): List<String> = toolResults(runTurn(open(scripted(script), limited(context), tools), "go")).map { it.second }

    private suspend fun CoroutineScope.within(
        window: Int,
        script: String,
    ): List<String> = shown(script, context = ContextConfig(dedupWindowTurns = window))

    private fun pointers(shown: List<String>): List<Boolean> = shown.map { it.startsWith("unchanged since turn ") }

    @Test
    fun bigOutputMatchesTheArchive() =
        runTest {
            val context = ContextConfig(toolOutputVisibleBytes = 120, toolOutputHeadLines = 2, toolOutputTailLines = 2)
            val opened = open(scenario("big_tool_output"), limited(context))
            val events = runTurn(opened, "big_tool_output")

            assertMatchesArchive("big_tool_output", events)
            val result = events.filterIsInstance<Event.ToolCallDone>().single().result
            val whole =
                opened.store
                    .get(result.archive!!.id)
                    .decodeToString()
            assertEquals((1..20).map { "line ${it.toString().padStart(2, '0')}" }, whole.lines())
        }

    @Test
    fun aRepeatedReadPointsAtTheFirst() =
        runTest {
            val opened = open(scripted(calls("list", "list", "list")), tools = STUB_TOOLS + Listing())
            val done = runTurn(opened, "go").filterIsInstance<Event.ToolCallDone>().map { it.result }

            val first = done.first().archive!!.id
            val pointer = "unchanged since turn 1, see #$first (expand to re-show)"
            assertEquals(listOf(LONG, pointer, pointer), done.map { it.visible })
        }

    @Test
    fun aChangedOutputIsShownAgain() =
        runTest {
            val listing = Listing()
            val opened = open(scripted(oneReadPerTurn), tools = STUB_TOOLS + listing)
            val first = toolResults(runTurn(opened, "go"))
            listing.now = "$LONG, and one more"
            val second = toolResults(runTurn(opened, "again"))

            assertEquals(listOf(true to LONG), first)
            assertEquals(listOf(true to "$LONG, and one more"), second)
        }

    @Test
    fun aWriteBelowTheSubjectAndACommandForgetTheRead() =
        runTest {
            assertEquals(listOf(false, false, false, true), pointers(shown(calls("list", "touch", "list", "list"))))
            assertEquals(listOf(false, false, false), pointers(shown(calls("list", "shell", "list"))))
        }

    @Test
    fun theWindowCountsProviderCallsAndZeroTurnsItOff() =
        runTest {
            val apart = calls("list", "echo", "list")
            assertEquals(listOf(false, false, true), pointers(within(3, apart)))
            assertEquals(listOf(false, false, false), pointers(within(2, apart)))
            assertEquals(listOf(false, false), pointers(within(0, calls("list", "list"))))
        }

    @Test
    fun aShortOutputIsRepeatedRatherThanPointedAt() =
        runTest {
            assertEquals(listOf("ok", "ok"), shown(calls("list", "list"), STUB_TOOLS + Listing(now = "ok")))
        }

    /** The result a pointer would name is no longer in the conversation. */
    @Test
    fun aRewindForgetsWhatTheModelSaw() =
        runTest {
            val opened = open(scripted(oneReadPerTurn), tools = STUB_TOOLS + Listing())
            runTurn(opened, "go")
            opened.session.submit(Submission.Rewind(1, code = false, conversation = true))
            val again = runTurn(opened, "again")

            assertTrue(again.any { it is Event.Rewound })
            assertEquals(listOf(true to LONG), toolResults(again))
        }

    /** Ids, hits and what `expand` shows have to be the bytes themselves. */
    @Test
    fun aJsonAnswerIsFoldedUnlessItsToolShowsTheTextItself() =
        runTest {
            val node = """{"type":"ROW","fill":{"color":"red","blend":"multiply"},"visible":true}"""
            val json = List(20) { node }.joinToString(",", "[", "]")

            suspend fun answerOf(tool: String): ToolResult {
                val listing = Listing(stubSpec(tool, "a stub", Risk.READ_ONLY, Concurrency.PARALLEL), json)
                val opened = open(scripted(calls(tool)), tools = listOf(listing))
                val result = runTurn(opened, "go").filterIsInstance<Event.ToolCallDone>().single().result
                assertEquals(json, opened.store.get(result.archive!!.id).decodeToString())
                return result
            }

            listOf("bash", "query").forEach { tool ->
                val result = answerOf(tool)
                assertEquals(20, result.visible.lines().count { it == "[ROW] template=e1" })
                assertTrue(result.visible.endsWith("JSON folded; expand #${result.archive!!.id}]"), result.visible)
            }
            listOf("read", "grep", "expand").forEach { assertEquals(json, answerOf(it).visible) }
        }
}
