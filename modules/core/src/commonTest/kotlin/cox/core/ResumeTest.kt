package cox.core

import cox.protocol.Config
import cox.protocol.Content
import cox.protocol.Event
import cox.protocol.Level
import cox.protocol.PermissionMode
import cox.protocol.PermissionsConfig
import cox.protocol.Provider
import cox.protocol.RolloutRead
import cox.protocol.SessionId
import cox.protocol.Store
import cox.protocol.StoreError
import cox.protocol.StoreException
import cox.protocol.Submission
import cox.protocol.Tier
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** A session reopened from its rollout sends what the live one would have sent. */
class ResumeTest {
    private fun route(opened: Opened): Route {
        val picked =
            Router.pick(
                opened.setup.config,
                cox.protocol.Job.Main,
                Tier.CODE,
                Overrides(),
                confirmThink = true,
            )
        return (picked as Routed.To).route
    }

    private fun request(
        opened: Opened,
        messages: List<cox.protocol.Message>,
    ) = Context.assemble(
        messages,
        route(opened),
        offeredTools(STUB_TOOLS.map { it.spec }),
        Surroundings(CWD, date = "", mode = PermissionMode.DEFAULT),
    )

    @Test
    fun theRolloutRebuildsTheRequestOfTheLiveSession() =
        runTest {
            val opened = open(scenario("one_tool"))
            runTurn(opened, "one_tool")
            val live = opened.session.history()
            val recorded = opened.store.rolloutRead(opened.session.id).events

            val rebuilt = History.of(recorded)

            assertTrue(recorded.size >= FULL_TOOL_TURN, "a whole tool turn, got ${recorded.size}")
            assertEquals(live, rebuilt.messages)
            assertEquals(request(opened, live), request(opened, rebuilt.messages))
            assertTrue(live.any { message -> message.content.any { it is Content.ToolResult } })
        }

    @Test
    fun aResumedSessionKeepsItsIdAndItsHistoryAndGoesOn() =
        runTest {
            val json = """{"turn": [{"text": "first"}, {"text": "second"}]}"""
            val provider = scripted(json)
            val opened = open(provider)
            runTurn(opened, "one")
            val live = opened.session.history()

            val resumed = Session.resume(opened.setup, opened.session.id)

            assertEquals(opened.session.id, resumed.id)
            assertEquals(live, resumed.history())
            // The stream of a reopened session starts with the session, which the rollout already holds.
            assertEquals(Event.SessionStarted(resumed.id, "", CWD), resumed.events.receive())

            val events = runTurn(Opened(resumed, opened.store, opened.setup), "two")
            val started = events.filterIsInstance<Event.TurnStarted>().single()
            assertEquals(2, started.seq)
            assertEquals(live.size + 2, resumed.history().size)
            assertEquals(
                1,
                opened.store
                    .rolloutRead(resumed.id)
                    .events
                    .count { it is Event.SessionStarted },
            )
        }

    @Test
    fun resumeRestoresTheLastRecordedPermissionMode() =
        runTest {
            val opened = open(scenario("text_only"))

            for (mode in listOf(PermissionMode.PLAN, PermissionMode.AUTO)) {
                opened.session.submit(Submission.SetPermissionMode(mode))
            }

            val history = History.of(opened.store.rolloutRead(opened.session.id).events)
            assertEquals(PermissionMode.AUTO, history.permissionMode)
        }

    // One turn in a session configured [configured], then the session is resumed under [resumedConfig] and
    // asked for a write. Returns the events of that turn, up to its first question.
    private suspend fun TestScope.resumeThenWrite(
        configured: PermissionMode,
        resumedConfig: Config,
        store: (MemoryStore) -> Store = { it },
    ): List<Event> {
        val memory = MemoryStore()
        val opened = open(scenario("text_only"), plan(configured), store = memory)
        runTurn(opened, "hi")
        val setup =
            opened.setup.copy(
                config = resumedConfig,
                provider = scenario("ask_then_deny"),
                store = store(memory),
            )
        val resumed = Session.resume(setup, opened.session.id)
        val running = turn(resumed, "write")
        val events = resumed.events.until { it is Event.TurnDone || it is Event.ApprovalRequired }
        resumed.interrupt()
        running.join()
        return events
    }

    private fun plan(mode: PermissionMode): Config = testConfig().copy(permissions = PermissionsConfig(mode = mode))

    private fun deniedAsPlan(events: List<Event>): Boolean {
        val results = toolResults(events)
        return events.none { it is Event.ApprovalRequired } &&
            results.size == 1 &&
            !results[0].first &&
            "plan mode" in results[0].second
    }

    @Test
    fun aSessionOpenedInPlanResumesInPlanWhateverTheConfigSaysNow() =
        runTest {
            val events = resumeThenWrite(PermissionMode.PLAN, testConfig())

            assertTrue(deniedAsPlan(events), "resumed wider than plan: $events")
        }

    @Test
    fun aRolloutWithoutAModeRecordResumesInTheConfiguredMode() =
        runTest {
            val events =
                resumeThenWrite(PermissionMode.DEFAULT, plan(PermissionMode.PLAN)) { memory ->
                    Rewritten(memory) { read -> read.copy(events = read.events.filterNot { it is Event.StateChanged }) }
                }

            assertTrue(deniedAsPlan(events), "an old rollout ignored the configured mode: $events")
        }

    @Test
    fun aLastLineCutShortIsDroppedAndTheSessionSaysSo() =
        runTest {
            val opened = open(scenario("text_only"))
            runTurn(opened, "hi")
            val cut = Rewritten(opened.store) { it.copy(truncated = true) }

            val resumed = Session.resume(opened.setup.copy(store = cut), opened.session.id)
            resumed.events.receive()

            val notice = Event.Notice(Level.WARN, "last rollout line was truncated and dropped")
            assertEquals(notice, resumed.events.receive())
        }

    @Test
    fun aSessionThatNeverWroteCannotBeResumed() =
        runTest {
            val opened = open(scenario("text_only"))

            val failure = assertFailsWith<StoreException> { Session.resume(opened.setup, SessionId.new()) }

            assertEquals(StoreError.NotFound, failure.error)
        }

    @Test
    fun aForkStartsFromTheParentsTurnsAndAHandoffFromItsSummary() =
        runTest {
            val json = """{"turn": [{"text": "first"}, {"text": "second"}, {"text": "third"}]}"""
            val provider: Provider = scripted(json)
            val opened = open(provider)
            runTurn(opened, "one")
            val afterOne = opened.session.history()
            runTurn(opened, "two")
            val parent = opened.store.rolloutRead(opened.session.id).events

            val fork = Session.child(opened.setup, opened.session.id, Lineage.fork(parent, turn = 1))

            assertEquals(afterOne, fork.history())
            assertEquals(opened.session.history(), History.of(Lineage.fork(parent)).messages)
            // The child's own rollout rebuilds the child, and names the parent only in its row.
            val recorded = opened.store.rolloutRead(fork.id).events
            assertEquals(Event.SessionStarted(fork.id, "", CWD), recorded.first())
            assertEquals(afterOne, History.of(recorded).messages)
            assertEquals(
                opened.session.id,
                opened.store
                    .recorded()
                    .sessions
                    .last()
                    .parentId,
            )
            val next = runTurn(Opened(fork, opened.store, opened.setup), "go on")
            assertEquals(2, next.filterIsInstance<Event.TurnStarted>().single().seq)

            val handoff =
                Session.child(
                    opened.setup,
                    opened.session.id,
                    Lineage.handoff(opened.session.id, "ship it", "did a"),
                )
            val seeded =
                handoff
                    .history()
                    .single()
                    .content
                    .single() as Content.Text
            assertEquals("[Handoff from session ${opened.session.id}]\n\ndid a\n\nObjective: ship it", seeded.text)
            val empty = Lineage.handoff(opened.session.id, "ship it")
            val text =
                (
                    History
                        .of(empty)
                        .messages
                        .single()
                        .content
                        .single() as Content.Text
                ).text
            assertTrue("(no summary: the summariser returned nothing)" in text, text)
        }

    // A store whose rollout reads come back changed, for rollouts no current session would write.
    private class Rewritten(
        private val inner: MemoryStore,
        private val change: (RolloutRead) -> RolloutRead,
    ) : Store by inner {
        override suspend fun rolloutRead(session: SessionId): RolloutRead = change(inner.rolloutRead(session))
    }

    private companion object {
        const val FULL_TOOL_TURN = 15
    }
}
