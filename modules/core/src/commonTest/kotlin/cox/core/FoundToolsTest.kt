package cox.core

import cox.protocol.Concurrency
import cox.protocol.Event
import cox.protocol.Level
import cox.protocol.ProviderEvent
import cox.protocol.Request
import cox.protocol.Risk
import cox.protocol.Submission
import cox.protocol.Tool
import cox.protocol.ToolCx
import cox.protocol.ToolOutput
import cox.protocol.ToolSpec
import cox.provider.testkit.Scripted
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.putJsonArray
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val FETCH = "web_fetch"
private const val ISSUE = "mcp__gh__issue"

private fun deferred(name: String): Tool =
    object : Tool {
        override val spec: ToolSpec =
            stubSpec(name, "found through tool_search", Risk.READ_ONLY, Concurrency.PARALLEL).copy(deferred = true)

        override fun subject(input: JsonElement): String = name

        override suspend fun call(
            input: JsonElement,
            cx: ToolCx,
        ): ToolOutput = ToolOutput("$name ran", isError = false)
    }

/** Answers every call as `tool_search` does, naming [found]; a failed answer names them too. */
private class Finder(
    name: String,
    private vararg val found: String,
    private val isError: Boolean = false,
) : Tool {
    override val spec = stubSpec(name, "finds tools", Risk.READ_ONLY, Concurrency.PARALLEL)

    override fun subject(input: JsonElement): String = "query"

    override suspend fun call(
        input: JsonElement,
        cx: ToolCx,
    ): ToolOutput =
        ToolOutput(
            text = found.joinToString(),
            isError = isError,
            structured = buildJsonObject { putJsonArray("discovered") { found.forEach { add(it) } } },
        )
}

private class Recorder(
    private val inner: Scripted,
) : cox.protocol.Provider by inner {
    val offered = ArrayList<List<String>>()

    override fun stream(request: Request): Flow<ProviderEvent> {
        offered += request.tools.map { it.name }
        return inner.stream(request)
    }
}

private fun calling(vararg tools: String): Scripted =
    scripted(
        tools.joinToString(",", """{"turn": [""", """,{"text": "done"},{"text": "again"}]}""") {
            """{"tool_calls": [{"name": "$it", "input": {}}]}"""
        },
    )

/** A deferred tool stays out of the request until `tool_search` names it, and is callable from then on. */
class FoundToolsTest {
    private fun notices(events: List<Event>): List<String> =
        events.filterIsInstance<Event.Notice>().filter { it.level == Level.INFO }.map { it.text }

    private suspend fun TestScope.opened(
        provider: Recorder,
        vararg finders: Tool,
    ): Opened = open(provider, tools = finders.toList() + deferred(ISSUE) + deferred(FETCH) + Echo)

    @Test
    fun aFoundToolJoinsTheNextRequestAfterTheCoreToolsAndRuns() =
        runTest {
            val provider = Recorder(calling("tool_search", FETCH))
            val events = runTurn(opened(provider, Finder("tool_search", FETCH)), "fetch it")

            val core = listOf("echo", "tool_search")
            assertEquals(listOf(core, core + FETCH, core + FETCH), provider.offered)
            assertEquals(listOf(true to FETCH, true to "$FETCH ran"), toolResults(events))
            assertEquals(
                listOf("discovered tools $FETCH: their schemas join the next request, which re-caches the prefix once"),
                notices(events),
            )
        }

    @Test
    fun aToolFoundAgainChangesNothingAndANewOneGoesLast() =
        runTest {
            val first = Finder("tool_search", FETCH)
            val provider = Recorder(calling("tool_search", "tool_search"))
            val events = runTurn(opened(provider, first), "twice")

            assertEquals(1, notices(events).size)
            assertEquals(provider.offered[1], provider.offered[2])
            val specs = listOf(deferred(ISSUE), Echo, deferred(FETCH)).map { it.spec }
            assertEquals(listOf("echo", FETCH, ISSUE), offeredTools(specs, listOf(FETCH, ISSUE)).map { it.name })
        }

    @Test
    fun onlyASuccessfulToolSearchCountsAndOnlyForADeferredToolTheSessionHas() =
        runTest {
            val finders =
                arrayOf<Tool>(Finder("lookup", FETCH), Finder("tool_search", FETCH, isError = true))
            val provider = Recorder(calling("lookup", "tool_search"))
            val events = runTurn(opened(provider, *finders), "no")

            assertTrue(notices(events).isEmpty(), "${notices(events)}")
            assertFalse(provider.offered.any { FETCH in it }, "${provider.offered}")
            assertEquals(listOf("echo"), offeredTools(listOf(Echo.spec), listOf("gone", "echo")).map { it.name })
        }

    @Test
    fun aResumedSessionAndOneRewoundStillOfferIt() =
        runTest {
            val provider = Recorder(calling("tool_search"))
            val opened = opened(provider, Finder("tool_search", FETCH))
            runTurn(opened, "find")
            opened.session.submit(Submission.Rewind(toTurn = 1, code = false, conversation = true))

            val resumed = Session.resume(opened.setup, opened.session.id)
            runTurn(Opened(resumed, opened.store, opened.setup), "go on")

            assertEquals(listOf("echo", "tool_search", FETCH), provider.offered.last())
        }
}
