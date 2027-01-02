package cox.core

import cox.protocol.CallId
import cox.protocol.Concurrency
import cox.protocol.Config
import cox.protocol.ContextConfig
import cox.protocol.Event
import cox.protocol.ModelId
import cox.protocol.ProviderEvent
import cox.protocol.Request
import cox.protocol.Risk
import cox.protocol.StopReason
import cox.protocol.Tool
import cox.protocol.ToolCx
import cox.protocol.ToolOutput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val PAGE_LINES = 60

/** What the turns of a session send once their first results are old. */
class MicrocompactSessionTest {
    /** Read-only; the same long answer for the same subject. */
    private object Page : Tool {
        override val spec = stubSpec("page", "a long page", Risk.READ_ONLY, Concurrency.PARALLEL)

        override fun subject(input: JsonElement): String = input.toString()

        override suspend fun call(
            input: JsonElement,
            cx: ToolCx,
        ): ToolOutput = ToolOutput(text(input.toString()), isError = false)

        fun text(subject: String): String = List(PAGE_LINES) { "$subject line $it" }.joinToString("\n")
    }

    private fun input(page: String) = buildJsonObject { put("page", page) }

    private suspend fun FlowCollector<ProviderEvent>.read(page: String) {
        emit(ProviderEvent.MessageStart(ModelId(CODE_MODEL)))
        emit(ProviderEvent.ToolUseStart(CallId.new(), Page.spec.name))
        emit(ProviderEvent.ToolUseInputDelta(input(page).toString()))
        emit(ProviderEvent.ToolUseEnd)
        emit(ProviderEvent.Stop(StopReason.EndTurn))
        emit(usage())
    }

    /** One turn per page: a call for it, then an answer. */
    private fun pages(vararg names: String): Staged =
        Staged(
            *names
                .flatMap { name ->
                    listOf<suspend FlowCollector<ProviderEvent>.(Request) -> Unit>({ read(name) }, { say("read") })
                }.toTypedArray(),
        )

    private fun config(): Config = testConfig().copy(context = ContextConfig(keepTurns = 1, microcompactAfterTurns = 1))

    private fun sent(request: Request): List<String> = toolResultsIn(request.messages).map { it.second }

    private fun page(name: String): String = Page.text(input(name).toString())

    private suspend fun CoroutineScope.play(
        opened: Opened,
        turns: Int,
    ): List<Event> = (1..turns).flatMap { runTurn(opened, "turn $it") }

    @Test
    fun anOldResultIsSentAsAMarkerAndTheSessionKeepsItWhole() =
        runTest {
            val staged = pages("a", "b")
            val opened = open(staged, config(), listOf(Page))
            val done = play(opened, 2).filterIsInstance<Event.ToolCallDone>()

            val row = done.first().result.archive!!
            val marker = "[old result cleared; 2 KiB archived; expand #${row.id}]"
            assertEquals(listOf(marker, page("b")), sent(staged.requests.last()))
            assertEquals(emptyList(), unansweredToolUses(staged.requests.last().messages))
            // Only the request is shorter: the history, the rollout and the archive hold every byte.
            assertEquals(listOf(page("a"), page("b")), toolResultsIn(opened.session.history()).map { it.second })
            val recorded = opened.store.rolloutRead(opened.session.id).events
            assertEquals(listOf(page("a"), page("b")), toolResults(recorded).map { it.second })
            assertEquals(page("a"), opened.store.get(row.id).decodeToString())
        }

    @Test
    fun theRequestsOfOneTurnExtendEachOther() =
        runTest {
            val staged = pages("a", "b", "c", "d")
            play(open(staged, config(), listOf(Page)), turns = 4)

            staged.requests.chunked(2).forEach { (first, second) ->
                assertEquals(first.messages, second.messages.take(first.messages.size))
            }
        }

    @Test
    fun aResumedSessionSendsWhatTheLiveOneWould() =
        runTest {
            val staged = pages("a", "b", "c")
            val opened = open(staged, config(), listOf(Page))
            play(opened, turns = 2)

            val resumed = Session.resume(opened.setup, opened.session.id)
            resumed.events.receive()
            runTurn(Opened(resumed, opened.store, opened.setup), "turn 3")

            val live = pages("a", "b", "c")
            play(open(live, config(), listOf(Page)), turns = 3)
            assertEquals(live.requests.map { shape(it) }, staged.requests.map { shape(it) })
            assertTrue(sent(staged.requests.last()).first().startsWith("[old result cleared; "))
        }

    // Ids differ from session to session.
    private fun shape(request: Request): List<String> = sent(request).map { it.substringBefore("expand #") }

    /** A pointer to the first read would name a result the request no longer carries. */
    @Test
    fun aReadWhoseResultWasClearedIsShownAgain() =
        runTest {
            val opened = open(pages("a", "b", "a"), config(), listOf(Page))

            assertEquals(listOf(page("a"), page("b"), page("a")), toolResults(play(opened, 3)).map { it.second })
        }
}
