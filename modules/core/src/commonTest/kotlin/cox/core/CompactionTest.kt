package cox.core

import cox.protocol.CallId
import cox.protocol.Caps
import cox.protocol.CompactReason
import cox.protocol.Concurrency
import cox.protocol.Content
import cox.protocol.ContextConfig
import cox.protocol.Event
import cox.protocol.Hook
import cox.protocol.HookEvent
import cox.protocol.HookOutcome
import cox.protocol.ItemKind
import cox.protocol.Job
import cox.protocol.Level
import cox.protocol.ModelId
import cox.protocol.Provider
import cox.protocol.ProviderError
import cox.protocol.ProviderEvent
import cox.protocol.ProviderException
import cox.protocol.ProviderId
import cox.protocol.Request
import cox.protocol.Risk
import cox.protocol.StopReason
import cox.protocol.Submission
import cox.protocol.Tier
import cox.protocol.Tool
import cox.protocol.ToolCx
import cox.protocol.ToolOutput
import cox.tokens.estimate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

private const val WINDOW = 4000
private const val FULL = 12_000

private typealias Answer = suspend FlowCollector<ProviderEvent>.() -> Unit

/** Read-only; always answers with [text]. */
private class Page(
    private val text: String,
) : Tool {
    override val spec = stubSpec("page", "a page", Risk.READ_ONLY, Concurrency.PARALLEL)

    override fun subject(input: JsonElement): String = "page"

    override suspend fun call(
        input: JsonElement,
        cx: ToolCx,
    ): ToolOutput = ToolOutput(text, isError = false)
}

private fun reading(
    tool: String,
    page: String,
): Answer =
    {
        emit(ProviderEvent.MessageStart(ModelId(CODE_MODEL)))
        emit(ProviderEvent.ToolUseStart(CallId.new(), tool))
        emit(ProviderEvent.ToolUseInputDelta(buildJsonObject { put("page", page) }.toString()))
        emit(ProviderEvent.ToolUseEnd)
        emit(ProviderEvent.Stop(StopReason.EndTurn))
        emit(usage())
    }

/** One summary takes the place of the old turns (the archive's `compact.rs`). */
class CompactionTest {
    private val summary = "## Goal\nkeep the parser change small. ".repeat(20).trim()
    private val another = "## Goal\nand cover it with a test. ".repeat(20).trim()

    /** Answers main calls with [main] in order, then with "ok", and summary calls with the next of [summaries]. */
    private class Model(
        private val summaries: ArrayDeque<Answer>,
        private val window: Int = 0,
        private val main: ArrayDeque<Answer> = ArrayDeque(),
    ) : Provider {
        val asked = ArrayList<Request>()
        val sent = ArrayList<Request>()

        override val id: ProviderId = ProviderId.Local
        override val capabilities: Caps
            get() = Caps(cache = false, thinking = false, serverTools = false, countTokens = false, maxContext = window)

        override fun stream(request: Request): Flow<ProviderEvent> =
            flow {
                if (request.job == Job.Compact) {
                    asked += request
                    summaries.removeFirst().invoke(this)
                } else {
                    sent += request
                    (main.removeFirstOrNull() ?: { say("ok") }).invoke(this)
                }
            }

        override suspend fun countTokens(request: Request): Int = estimate(request).tokens
    }

    private fun model(
        vararg summaries: String,
        window: Int = 0,
    ): Model = Model(ArrayDeque(summaries.map { text -> { say(text, costUsd = SUMMARY_COST) } }), window)

    /** The model's window comes from the provider here, and two turns are kept. */
    private val config = testConfig().copy(context = ContextConfig(keepTurns = 2), providers = cox.protocol.Providers())

    private suspend fun CoroutineScope.talked(
        model: Model,
        vararg prompts: String,
        tweak: SessionSetup.() -> SessionSetup = { this },
    ): Opened = open(model, config, tweak = tweak).also { opened -> prompts.forEach { runTurn(opened, it) } }

    private suspend fun compact(
        opened: Opened,
        focus: String? = null,
    ): List<Event> {
        val before = recorded(opened).size
        opened.session.submit(Submission.Compact(focus))
        return recorded(opened).drop(before)
    }

    private suspend fun recorded(opened: Opened): List<Event> = opened.store.rolloutRead(opened.session.id).events

    private fun texts(messages: List<cox.protocol.Message>): List<String> =
        messages.map { message -> message.content.filterIsInstance<Content.Text>().joinToString("") { it.text } }

    private fun warnings(events: List<Event>): List<String> =
        events.filterIsInstance<Event.Notice>().filter { it.level == Level.WARN }.map { it.text }

    private fun head(turns: Int): String = "[Compacted summary of $turns earlier turn(s)]\n\n"

    @Test
    fun theOldTurnsBecomeOneSummaryAndTheLastTwoStay() =
        runTest {
            val model = model(summary)
            val opened = talked(model, "one", "two", "three")
            val before = opened.session.history()
            val events = compact(opened, focus = "the parser")

            val after = opened.session.history()
            assertEquals(listOf(head(1) + summary, "two", "ok", "three", "ok"), texts(after))
            assertEquals(before.drop(2), after.drop(1))

            val done = events.filterIsInstance<Event.Compacted>().single()
            val prompt =
                recorded(
                    opened,
                ).filterIsInstance<Event.ItemStarted>().first { it.kind is ItemKind.UserMessage }
            assertEquals(listOf(prompt.item), done.dropped)
            assertEquals(CompactReason.MANUAL, done.reason)

            val asked = model.asked.single()
            assertEquals(listOf("user: one\nassistant: ok"), texts(asked.messages))
            assertTrue(
                asked.system
                    .single()
                    .text
                    .endsWith("\n\nFocus on: the parser"),
            )
            assertEquals(Tier.CHEAP, asked.tier)
            assertEquals(
                1,
                opened.store
                    .recorded()
                    .usage
                    .count { it.job == Job.Compact },
            )
        }

    @Test
    fun theRolloutKeepsEverythingAndRebuildsTheShortConversation() =
        runTest {
            val opened = talked(model(summary, another), "one", "two", "three")
            compact(opened)
            runTurn(opened, "four")
            compact(opened)

            val live = opened.session.history()
            assertEquals(listOf(head(1) + another, "three", "ok", "four", "ok"), texts(live))
            val rebuilt = History.of(recorded(opened))
            assertEquals(live, rebuilt.messages)
            assertEquals(opened.session.turnMarks(), rebuilt.turnMarks)
            val prompts = recorded(opened).filterIsInstance<Event.ItemStarted>().map { it.kind }
            assertEquals(4, prompts.filterIsInstance<ItemKind.UserMessage>().size)
        }

    /** What the first summary says is part of what the second one summarises. */
    @Test
    fun aSecondSummaryReadsTheFirst() =
        runTest {
            val model = model(summary, another)
            val opened = talked(model, "one", "two", "three")
            compact(opened)
            runTurn(opened, "four")
            compact(opened)

            assertEquals(
                listOf("user: ${head(1)}$summary\nuser: two\nassistant: ok"),
                texts(model.asked.last().messages),
            )
        }

    @Test
    fun aRewindAfterACompactionCutsAtTheTurn() =
        runTest {
            val opened = talked(model(summary), "one", "two", "three")
            compact(opened)
            opened.session.submit(Submission.Rewind(THIRD, code = false, conversation = true))

            assertEquals(listOf(head(1) + summary, "two", "ok"), texts(opened.session.history()))
        }

    /** The result of a tool takes the conversation over the limit, and the call that would send it compacts first. */
    @Test
    fun aRequestNearTheWindowCompactsInTheMiddleOfATurn() =
        runTest {
            val long = "x".repeat(FULL)
            val main = ArrayDeque(listOf<Answer>({ say("ok") }, { say("ok") }, reading("page", "a")))
            val model = Model(ArrayDeque(listOf<Answer>({ say(summary) })), WINDOW, main)
            val opened = talked(model, "one", "two", "three") { copy(tools = listOf(Page(long))) }
            val events = recorded(opened)

            assertEquals(CompactReason.PRE_CALL, events.filterIsInstance<Event.Compacted>().single().reason)
            val last = model.sent.last().messages
            assertEquals(listOf(head(1) + summary, "two", "ok", "three"), texts(last).take(4))
            assertEquals(listOf(false to long), toolResultsIn(last))
            assertEquals(emptyList(), unansweredToolUses(last))
            assertEquals(StopReason.EndTurn, stopOf(events))
            assertEquals(opened.session.history(), History.of(events).messages)
        }

    @Test
    fun aRequestFarFromTheWindowDoesNotCompact() =
        runTest {
            val model = model(window = WINDOW * 10)
            talked(model, "one", "two", "three")

            assertEquals(emptyList(), model.asked)
        }

    /** A turn tries once; the next one tries again. */
    @Test
    fun aSummaryTooShortToUseKeepsTheConversation() =
        runTest {
            val model = model("short", summary, window = WINDOW)
            val opened = talked(model, "one", "two")
            val third = runTurn(opened, "y".repeat(FULL))

            assertEquals(
                listOf("compaction failed, the conversation is kept: the summary has under 500 characters"),
                warnings(third),
            )
            assertEquals(listOf("one", "ok", "two", "ok"), texts(opened.session.history()).take(4))
            assertEquals(1, model.asked.size)

            assertEquals(1, runTurn(opened, "four").count<Event.Compacted>())
        }

    @Test
    fun aTranscriptTheModelRefusesIsSentAgainWithShortResults() =
        runTest {
            val refuse: Answer = {
                throw ProviderException(ProviderError.ContextTooLong(WINDOW, FULL))
            }
            val long = "a".repeat(FULL)
            val main = ArrayDeque(listOf(reading("page", "a")))
            val model = Model(ArrayDeque(listOf(refuse, { say(summary) })), main = main)
            val opened = talked(model, "one", "two", "three") { copy(tools = listOf(Page(long))) }
            compact(opened)

            val (whole, cut) = model.asked.map { texts(it.messages).single() }
            assertContains(whole, long)
            assertFalse(long in cut)
            assertContains(cut, "characters left out")
            val row =
                recorded(opened)
                    .filterIsInstance<Event.ToolCallDone>()
                    .single()
                    .result.archive!!
                    .id
            assertContains(cut, "tool_result (archived #$row): aaa")
            assertEquals(head(1) + summary, texts(opened.session.history()).first())
        }

    /** A conversation that filled a large window may not fit the small model even then: its middle goes. */
    @Test
    fun aTranscriptStillTooLongIsCutToItsEnds() =
        runTest {
            val refuse: Answer = { throw ProviderException(ProviderError.ContextTooLong(WINDOW, FULL)) }
            val model = Model(ArrayDeque(listOf(refuse, refuse, { say(summary) })))
            val opened = talked(model, "first " + "a".repeat(FULL), "two", "three", "four")
            assertEquals(1, compact(opened).count<Event.Compacted>())

            val last = texts(model.asked.last().messages).single()
            assertTrue(last.startsWith("user: first aaa"))
            assertTrue(last.endsWith("user: two\nassistant: ok"))
            assertTrue(last.length < 2 * WINDOW + MARKER_CHARS, "${last.length} characters")
        }

    @Test
    fun aHookMayBlockIt() =
        runTest {
            val seen = ArrayList<Pair<HookEvent, JsonObject>>()
            val hook =
                object : Hook {
                    var verdict: HookOutcome = HookOutcome.Block("not now")

                    override fun interested(event: HookEvent): Boolean = true

                    override suspend fun run(
                        event: HookEvent,
                        payload: JsonElement,
                    ): HookOutcome {
                        if (event != HookEvent.PRE_COMPACT &&
                            event != HookEvent.POST_COMPACT
                        ) {
                            return HookOutcome.Continue
                        }
                        seen += event to payload as JsonObject
                        return verdict
                    }
                }
            val opened = talked(model(summary), "one", "two", "three") { copy(hook = hook) }
            assertEquals(listOf("compaction skipped by hook: not now"), warnings(compact(opened)))

            hook.verdict = HookOutcome.Continue
            assertEquals(1, compact(opened).count<Event.Compacted>())
            assertEquals(
                listOf(HookEvent.PRE_COMPACT, HookEvent.PRE_COMPACT, HookEvent.POST_COMPACT),
                seen.map { it.first },
            )
            assertEquals(JsonPrimitive("manual"), seen.last().second["trigger"])
        }

    @Test
    fun aShortSessionHasNothingToCompact() =
        runTest {
            val model = model()
            val opened = talked(model, "one", "two")

            val told = "compaction has nothing to do: the last 2 turn(s) are always kept"
            assertEquals(listOf(told), warnings(compact(opened)))
            assertEquals(emptyList(), model.asked)
        }

    @Test
    fun aRunningTurnIsNotCompactedFromOutside() =
        runTest {
            val staged = scripted("""{"turn":[{"tool_calls":[{"name":"slow","input":{}}]},{"text":"done"}]}""")
            val opened = open(staged)
            val running = turn(opened.session, "go")
            opened.session.events.until { it is Event.ToolCallRequested }
            opened.session.submit(Submission.Compact())
            val notice =
                opened.session.events
                    .until { it is Event.Notice }
                    .last()
            opened.session.interrupt()
            running.join()

            assertEquals("cannot compact while a turn is running", assertIs<Event.Notice>(notice).text)
        }

    private companion object {
        const val SUMMARY_COST = 0.01
        const val THIRD = 3
        const val MARKER_CHARS = 100
    }
}
