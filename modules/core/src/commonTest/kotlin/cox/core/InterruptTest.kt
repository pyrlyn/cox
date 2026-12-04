package cox.core

import cox.protocol.CallId
import cox.protocol.Concurrency
import cox.protocol.Content
import cox.protocol.CoreError
import cox.protocol.DecidedBy
import cox.protocol.Decision
import cox.protocol.Event
import cox.protocol.ItemKind
import cox.protocol.Job
import cox.protocol.ModelId
import cox.protocol.ProviderError
import cox.protocol.ProviderEvent
import cox.protocol.ProviderException
import cox.protocol.Risk
import cox.protocol.Role
import cox.protocol.StopReason
import cox.protocol.Submission
import cox.protocol.Tier
import cox.protocol.Tool
import cox.protocol.ToolCx
import cox.protocol.ToolOutput
import cox.protocol.ToolSpec
import cox.protocol.TurnId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/** What a turn does when it is stopped, and what a provider stream turns into. */
class InterruptTest {
    @Test
    fun interruptDuringTheStreamEndsTheTurnInterrupted() =
        runTest {
            val provider =
                Staged({
                    emit(ProviderEvent.MessageStart(ModelId(CODE_MODEL)))
                    emit(ProviderEvent.TextDelta("half an ans"))
                    awaitCancellation()
                })
            val opened = open(provider)
            val running = turn(opened.session, "go")
            val events =
                opened.session.events
                    .until { it is Event.TextDelta }
                    .toMutableList()

            opened.session.submit(Submission.Interrupt)
            events += opened.session.events.drain()
            running.join()

            assertEquals(StopReason.Interrupted, stopOf(events))
            assertFalse(events.any { it is Event.Error }, "an interrupt is not an error")
            // The reply's item is closed, and the text the user saw stays in the conversation.
            val reply =
                events
                    .filterIsInstance<Event.ItemStarted>()
                    .single { it.kind is ItemKind.AssistantMessage }
                    .item
            assertTrue(Event.ItemDone(reply) in events)
            val last = opened.session.history().last()
            assertEquals(Role.ASSISTANT to listOf<Content>(Content.Text("half an ans")), last.role to last.content)
            assertTrue(
                opened.store
                    .recorded()
                    .usage
                    .isEmpty(),
                "no usage was reported",
            )
        }

    @Test
    fun interruptWhileAskingAnswersNo() =
        runTest {
            val opened = open(scenario("ask_then_approve"))
            val running = turn(opened.session, "write")
            val events =
                opened.session.events
                    .until { it is Event.ApprovalRequired }
                    .toMutableList()

            opened.session.interrupt()
            events += opened.session.events.drain()
            running.join()

            val decided = events.filterIsInstance<Event.ApprovalDecided>().single()
            assertEquals(Decision.Deny("interrupted") to DecidedBy.USER, decided.decision to decided.by)
            assertEquals(listOf(false to "permission denied: interrupted"), toolResults(events))
            assertEquals(StopReason.Interrupted, stopOf(events))
        }

    @Test
    fun anInterruptBetweenTurnsStopsNothing() =
        runTest {
            val opened = open(scenario("text_only"))

            opened.session.interrupt()
            val events = runTurn(opened, "hi")

            assertEquals(StopReason.EndTurn, stopOf(events))
        }

    // A wire refuses a `tool_use` the next message does not answer, so the turn after an interrupted batch must
    // send a result for every call of that batch: the one that ran, and the one that was stopped.
    @Test
    fun theTurnAfterAnInterruptedBatchAnswersEveryToolUse() =
        runTest {
            val provider =
                Staged(
                    {
                        emit(ProviderEvent.ToolUseStart(CallId.new(), "echo"))
                        emit(ProviderEvent.ToolUseInputDelta("""{"text":"hi"}"""))
                        emit(ProviderEvent.ToolUseEnd)
                        emit(ProviderEvent.ToolUseStart(CallId.new(), "slow"))
                        emit(ProviderEvent.ToolUseEnd)
                        emit(usage())
                    },
                    { say("done") },
                )
            val opened = open(provider)
            val running = turn(opened.session, "go")
            opened.session.events.until { it is Event.ToolCallRequested }
            opened.session.interrupt()
            val interrupted = opened.session.events.drain()
            running.join()

            runTurn(opened, "again")

            val sent = provider.requests.last().messages
            assertEquals(StopReason.Interrupted, stopOf(interrupted))
            assertEquals(emptyList(), unansweredToolUses(sent))
            assertEquals(2, toolResultsIn(sent).size)
            assertEquals(true to "cancelled", toolResultsIn(sent).last())
            assertEquals(
                opened.session.history(),
                History.of(opened.store.rolloutRead(opened.session.id).events).messages,
            )
        }

    @Test
    fun cancellingTheCallerStillEndsTheTurnInTheRollout() =
        runTest {
            val opened = open(scenario("interrupt"))
            val running = turn(opened.session, "interrupt")
            opened.session.events.until { it is Event.ToolCallRequested }

            running.cancelAndJoin()

            val recorded = opened.store.rolloutRead(opened.session.id).events
            assertEquals(StopReason.Interrupted, (recorded.last() as Event.TurnDone).stop)
            // The calls never reported back, and the conversation still answers them.
            val rebuilt = History.of(recorded).messages
            assertEquals(emptyList(), unansweredToolUses(rebuilt))
            assertEquals(listOf(true to History.UNANSWERED), toolResultsIn(rebuilt))
        }

    // A session that died inside a batch left a rollout with no results and no end of turn. Resumed, its next
    // request must still be one a wire takes.
    @Test
    fun aRolloutCutInsideABatchResumesWithEveryToolUseAnswered() =
        runTest {
            val opened = open(scenario("interrupt"))
            val running = turn(opened.session, "interrupt")
            val cut = opened.session.events.until { it is Event.ToolCallRequested }
            opened.session.interrupt()
            running.join()
            val next = Event.TurnStarted(TurnId.new(), seq = 2, Job.Main, Tier.CODE, ModelId(CODE_MODEL))

            val rebuilt = History.of(cut + next).messages

            assertEquals(emptyList(), unansweredToolUses(rebuilt))
            assertEquals(listOf(true to History.UNANSWERED), toolResultsIn(rebuilt))
        }

    @Test
    fun endStopsTheTurnShutsTheToolsDownOnceAndClosesTheStream() =
        runTest {
            var shutdowns = 0
            val waiting =
                object : Tool {
                    override val spec =
                        ToolSpec(
                            "slow",
                            "",
                            JsonObject(emptyMap()),
                            deferred = false,
                            Risk.READ_ONLY,
                            Concurrency.PARALLEL,
                        )

                    override fun subject(input: JsonElement): String = "slow"

                    override suspend fun call(
                        input: JsonElement,
                        cx: ToolCx,
                    ): ToolOutput = awaitCancellation()

                    override suspend fun shutdown() {
                        shutdowns += 1
                    }
                }
            val opened = open(scenario("interrupt"), tools = listOf(waiting))
            val running = turn(opened.session, "interrupt")
            val events =
                opened.session.events
                    .until { it is Event.ToolCallRequested }
                    .toMutableList()

            opened.session.end()
            opened.session.end()
            running.join()
            for (event in opened.session.events) events += event

            assertEquals(StopReason.Interrupted, stopOf(events))
            assertEquals(1, shutdowns)
            assertTrue(
                opened.session.events
                    .receiveCatching()
                    .isClosed,
            )
            // A turn submitted to a session that ended does not run.
            opened.session.submit(userTurn("late"))
            assertEquals(
                1,
                opened.store
                    .rolloutRead(opened.session.id)
                    .events
                    .count { it is Event.TurnStarted },
            )
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aStreamedThoughtIsItsOwnItemClosedBeforeTheReply() =
        runTest {
            val provider =
                Staged({
                    emit(ProviderEvent.MessageStart(ModelId(CODE_MODEL)))
                    emit(ProviderEvent.ThinkingDelta("weigh "))
                    delay(THOUGHT.milliseconds)
                    emit(ProviderEvent.ThinkingDelta("options"))
                    emit(ProviderEvent.TextDelta("ok"))
                    emit(ProviderEvent.Stop(StopReason.EndTurn))
                    emit(usage())
                })
            val store = MemoryStore()
            val setup = SessionSetup(testConfig(), provider, STUB_TOOLS, store, store, CWD, timeSource = testTimeSource)
            val opened = Opened(Session.open(setup), store, setup)

            val events = runTurn(opened, "think")
            val stream = events.dropWhile { it !is Event.ContextBreakdown }.drop(1)
            val reply = stream.filterIsInstance<Event.ItemStarted>().first { it.kind is ItemKind.AssistantMessage }.item
            val thought = stream.filterIsInstance<Event.ItemStarted>().first { it.kind is ItemKind.Thinking }.item

            // The thought is listed, timed and closed before the reply opens, although the provider named its
            // model first.
            assertEquals(
                listOf(
                    Event.ItemStarted(thought, ItemKind.Thinking("", null)),
                    Event.ThinkingDelta(thought, "weigh "),
                    Event.ThinkingDelta(thought, "options"),
                    Event.ThinkingDone(thought, THOUGHT),
                    Event.ItemDone(thought),
                    Event.ItemStarted(reply, ItemKind.AssistantMessage("")),
                    Event.TextDelta(reply, "ok"),
                ),
                stream.take(STREAMED),
            )
            // Thinking without a signature is for display: it is not sent back.
            assertEquals(
                listOf<Content>(Content.Text("ok")),
                opened.session
                    .history()
                    .last()
                    .content,
            )
        }

    @Test
    fun aSignedToolCallKeepsItsSignatureInFrontOfItsToolUse() =
        runTest {
            val call = CallId.new()
            val provider =
                Staged(
                    {
                        emit(ProviderEvent.MessageStart(ModelId(CODE_MODEL)))
                        emit(ProviderEvent.TextDelta("calling echo"))
                        emit(ProviderEvent.ToolUseStart(call, "echo"))
                        emit(ProviderEvent.ToolUseSignature("sig-1"))
                        emit(ProviderEvent.ToolUseInputDelta("""{"text":"""))
                        emit(ProviderEvent.ToolUseInputDelta(""""hi"}"""))
                        emit(ProviderEvent.ToolUseEnd)
                        emit(ProviderEvent.Stop(StopReason.EndTurn))
                        emit(usage())
                    },
                    { say("done") },
                )
            val opened = open(provider)

            val events = runTurn(opened, "one_tool")
            val live = opened.session.history()
            val assistant = live[1].content

            assertEquals(listOf(true to "hi"), toolResults(events))
            assertIs<Content.Text>(assistant[0])
            assertEquals(Content.Thinking("", "sig-1"), assistant[1])
            assertIs<Content.ToolUse>(assistant[2])
            // The rollout rebuilds the block in the same place.
            assertEquals(live, History.of(opened.store.rolloutRead(opened.session.id).events).messages)

            // A signature binds the block to the model that wrote it: switching models drops it, here and on resume.
            opened.session.submit(Submission.SwitchModel(tier = Tier.CHEAP, model = null))
            val switched = opened.session.history()
            assertFalse(switched.any { message -> message.content.any { it is Content.Thinking } })
            assertEquals(switched, History.of(opened.store.rolloutRead(opened.session.id).events).messages)
        }

    @Test
    fun toolInputThatIsNotJsonReachesTheToolAsNull() =
        runTest {
            val provider =
                Staged(
                    {
                        emit(ProviderEvent.ToolUseStart(CallId.new(), "echo"))
                        emit(ProviderEvent.ToolUseInputDelta("{not json"))
                        emit(ProviderEvent.ToolUseEnd)
                        emit(usage())
                    },
                    { say("done") },
                )
            val opened = open(provider)

            val events = runTurn(opened, "go")

            assertEquals(
                JsonNull,
                events
                    .filterIsInstance<Event.ToolCallRequested>()
                    .single()
                    .call.input,
            )
            assertEquals(listOf(true to ""), toolResults(events))
        }

    @Test
    fun aProviderThatThrowsEndsTheTurnWithItsError() =
        runTest {
            val opened = open(Staged({ throw ProviderException(ProviderError.Overloaded) }))

            val events = runTurn(opened, "go")

            assertTrue(Event.Error(CoreError.Provider(ProviderError.Overloaded), fatal = false) in events)
            assertEquals(StopReason.Error, stopOf(events))
            assertTrue(
                opened.store
                    .recorded()
                    .usage
                    .isEmpty(),
            )
        }

    @Test
    fun aRefusalEndsTheTurnAsARefusal() =
        runTest {
            val provider =
                Staged({
                    emit(ProviderEvent.TextDelta("I will not"))
                    emit(ProviderEvent.Stop(StopReason.Refusal("policy")))
                    emit(usage())
                })
            val opened = open(provider)

            assertEquals(StopReason.Refusal("policy"), stopOf(runTurn(opened, "go")))
        }

    @Test
    fun aProviderThatReportsNoUsageGetsAnEstimatedRow() =
        runTest {
            val opened = open(Staged({ emit(ProviderEvent.TextDelta("hi")) }))

            val events = runTurn(opened, "go")
            val row =
                opened.store
                    .recorded()
                    .usage
                    .single()

            assertEquals(StopReason.EndTurn, stopOf(events))
            assertTrue(row.usage.estimated)
            assertTrue(row.usage.inputTokens > 0)
        }

    private companion object {
        const val THOUGHT = 1500L
        const val STREAMED = 7
    }
}
