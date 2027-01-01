package cox.core

import cox.protocol.Concurrency
import cox.protocol.Content
import cox.protocol.DecidedBy
import cox.protocol.Decision
import cox.protocol.Event
import cox.protocol.Level
import cox.protocol.PermissionMode
import cox.protocol.PermissionsConfig
import cox.protocol.Risk
import cox.protocol.StopReason
import cox.protocol.Submission
import cox.protocol.Tool
import cox.protocol.ToolCx
import cox.protocol.ToolOutput
import cox.protocol.ToolSpec
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The loop over the archive's scenarios: the scripted provider, the stub tools, the recorded event streams. */
class TurnTest {
    private suspend fun TestScope.run(
        name: String,
        change: (cox.protocol.Config) -> cox.protocol.Config = { it },
    ): Pair<List<Event>, Opened> {
        val opened = open(scenario(name), change(testConfig()))
        return runTurn(opened, name) to opened
    }

    // Runs scenario [name] to its first question, answers it, and returns the whole turn.
    private suspend fun TestScope.ask(
        name: String,
        decision: Decision,
        change: (cox.protocol.Config) -> cox.protocol.Config = { it },
    ): Pair<List<Event>, Opened> {
        val opened = open(scenario(name), change(testConfig()))
        val running = turn(opened.session, "write")
        val events =
            opened.session.events
                .until { it is Event.ApprovalRequired }
                .toMutableList()
        val call = (events.last() as Event.ApprovalRequired).call.id
        opened.session.submit(Submission.Approve(callId = call, decision = decision))
        events += opened.session.events.drain()
        running.join()
        return events to opened
    }

    @Test
    fun textOnlyMatchesTheArchive() =
        runTest {
            val (events, opened) = run("text_only")

            assertMatchesArchive("text_only", events)
            assertEquals(StopReason.EndTurn, stopOf(events))
            assertEquals(
                1,
                opened.store
                    .recorded()
                    .usage.size,
            )
        }

    @Test
    fun oneToolMatchesTheArchive() =
        runTest {
            val (events, opened) = run("one_tool")

            assertMatchesArchive("one_tool", events)
            assertEquals(
                2,
                opened.store
                    .recorded()
                    .usage.size,
            )
        }

    @Test
    fun threeParallelMatchesTheArchiveAndKeepsTheOrderTheModelAsked() =
        runTest {
            val (events, _) = run("three_parallel")

            assertMatchesArchive("three_parallel", events)
            assertEquals(listOf("a", "b", "c"), toolResults(events).map { it.second })
        }

    @Test
    fun allToolResultsOfABatchReturnInOneMessage() =
        runTest {
            val (_, opened) = run("three_parallel")

            val withResults =
                opened.session.history().filter { message ->
                    message.content.any { it is Content.ToolResult }
                }

            assertEquals(1, withResults.size)
            assertEquals(3, withResults.single().content.count { it is Content.ToolResult })
        }

    @Test
    fun providerErrorMatchesTheArchive() =
        runTest {
            val (events, _) = run("provider_error")

            assertMatchesArchive("provider_error", events)
            assertTrue(events.any { it is Event.Error })
            assertEquals(StopReason.Error, stopOf(events))
        }

    @Test
    fun maxTurnsMatchesTheArchive() =
        runTest {
            val (events, _) = run("max_turns") { it.copy(core = it.core.copy(maxTurns = 1)) }

            assertMatchesArchive("max_turns", events)
            assertEquals(StopReason.MaxTurns, stopOf(events))
        }

    @Test
    fun interruptWhileAToolRunsMatchesTheArchive() =
        runTest {
            val opened = open(scenario("interrupt"))
            val running = turn(opened.session, "interrupt")
            val events =
                opened.session.events
                    .until { it is Event.ToolCallRequested }
                    .toMutableList()

            opened.session.submit(Submission.Interrupt)
            events += opened.session.events.drain()
            running.join()

            assertMatchesArchive("interrupt", events)
            assertEquals(StopReason.Interrupted, stopOf(events))
        }

    @Test
    fun aWriteAsksAndRunsOnAllow() =
        runTest {
            val (events, _) = ask("ask_then_approve", Decision.Allow)

            assertMatchesArchive("ask_then_approve", events)
            assertEquals(listOf(true to "touched"), toolResults(events))
            assertTrue(
                events.any {
                    it is Event.ApprovalDecided && it.decision == Decision.Allow &&
                        it.by == DecidedBy.USER
                },
            )
        }

    @Test
    fun aWriteAsksAndFailsOnDeny() =
        runTest {
            val (events, _) = ask("ask_then_deny", Decision.Deny("no"))

            assertMatchesArchive("ask_then_deny", events)
            assertEquals(listOf(false to "permission denied: no"), toolResults(events))
            assertEquals(StopReason.EndTurn, stopOf(events))
        }

    @Test
    fun allowForSessionCoversTheNextCall() =
        runTest {
            val (events, opened) = ask("allow_for_session", Decision.AllowForSession)

            assertEquals(1, events.count<Event.ApprovalRequired>())
            assertEquals(2, toolResults(events).size)
            assertTrue(events.any { it is Event.ApprovalDecided && it.decision == Decision.AllowForSession })
            assertEquals(listOf(Grant("touch", "a")), opened.session.grants())
        }

    @Test
    fun aRevokedGrantAsksAgain() =
        runTest {
            val (covered, opened) = ask("revoke_grant", Decision.AllowForSession)
            val session = opened.session
            assertEquals(1, covered.count<Event.ApprovalRequired>())

            session.submit(Submission.RevokeGrant(tool = "touch", subject = "a"))

            assertEquals(Event.GrantRevoked("touch", "a"), session.events.receive())
            assertTrue(session.grants().isEmpty())

            val third = turn(session, "write again")
            val asked = session.events.until { it is Event.ApprovalRequired }
            assertIs<Event.ApprovalRequired>(asked.last())
            session.interrupt()
            third.join()

            // Resume replays the revoke: the grant does not come back.
            assertTrue(History.of(opened.store.rolloutRead(session.id).events).grants.isEmpty())
        }

    @Test
    fun revokingAGrantNobodyHoldsIsANotice() =
        runTest {
            val opened = open(scenario("text_only"))
            opened.session.events.receive()

            opened.session.submit(Submission.RevokeGrant(tool = "touch", subject = "a"))

            assertEquals(Event.Notice(Level.WARN, "no session grant touch a"), opened.session.events.receive())
        }

    @Test
    fun anEditedInputGoesBackThroughTheDecision() =
        runTest {
            val opened = open(scenario("ask_then_approve"))
            val session = opened.session
            val running = turn(session, "write")
            val events = session.events.until { it is Event.ApprovalRequired }.toMutableList()
            val first = (events.last() as Event.ApprovalRequired).call

            // The edit is still a write, so the edited call is asked about again, under its new subject.
            session.submit(Submission.Approve(first.id, Decision.Edit(buildJsonObject { put("path", "b") })))
            events += session.events.until { it is Event.ApprovalRequired }
            val second = (events.last() as Event.ApprovalRequired).call
            session.submit(Submission.Approve(second.id, Decision.AllowForSession))
            events += session.events.drain()
            running.join()

            assertEquals("a" to "b", first.subject to second.subject)
            assertEquals(first.id, second.id)
            assertEquals(listOf(true to "touched"), toolResults(events))
            // The grant is for what the user saw when they gave it.
            assertEquals(listOf(Grant("touch", "b")), session.grants())
            assertEquals(session.grants(), History.of(opened.store.rolloutRead(session.id).events).grants)
        }

    @Test
    fun planModeDeniesAWriteWithoutAsking() =
        runTest {
            val (events, _) =
                run(
                    "ask_then_deny",
                ) { it.copy(permissions = PermissionsConfig(mode = PermissionMode.PLAN)) }

            assertEquals(0, events.count<Event.ApprovalRequired>())
            val result = toolResults(events).single()
            assertFalse(result.first)
            assertTrue("plan mode" in result.second, result.second)
            assertTrue(events.any { it is Event.ApprovalDecided && it.by == DecidedBy.POLICY })
        }

    @Test
    fun noEventFollowsTheEndOfATurn() =
        runTest {
            val opened = open(scenario("text_only"))

            opened.session.submit(userTurn("hi"))
            val events = opened.session.events.drain()

            assertIs<Event.TurnDone>(events.last())
            assertTrue(
                opened.session.events
                    .tryReceive()
                    .isFailure,
            )
        }

    @Test
    fun everyRequestHasAUsageRow() =
        runTest {
            val (events, opened) = run("one_tool")
            val rows = opened.store.recorded().usage

            assertEquals(2, events.count<Event.Usage>())
            assertEquals(2, rows.size)
            // The ordinal of the provider call inside its turn.
            assertEquals(listOf(1, 2), rows.map { it.turn })
            assertEquals(setOf(CODE_MODEL), rows.map { it.model.value }.toSet())
        }

    @Test
    fun everyRequestEmitsItsContextBreakdownBeforeTheReply() =
        runTest {
            val (events, _) = run("one_tool")
            val splits = events.filterIsInstance<Event.ContextBreakdown>().map { it.breakdown }

            assertEquals(2, splits.size)
            for (split in splits) {
                assertEquals(CODE_WINDOW, split.window)
                assertTrue(split.system > 0 && split.tools > 0 && split.history > 0, "$split")
                assertEquals(split.total, split.system + split.tools + split.instructions + split.history)
            }
            assertTrue(splits[1].history > splits[0].history, "the tool round grew it")
            assertTrue(events.indexOfFirst { it is Event.ContextBreakdown } < events.indexOfFirst { it is Event.Usage })
        }

    @Test
    fun anUnknownToolFailsOnItsOwnAndTheTurnGoesOn() =
        runTest {
            val json = """{"turn": [{"tool_calls": [{"name": "nope", "input": {}}]}, {"text": "ok"}]}"""
            val opened = open(scripted(json))

            val events = runTurn(opened, "go")

            assertEquals(listOf(false to "unknown tool nope"), toolResults(events))
            assertEquals(0, events.count<Event.ApprovalRequired>())
            assertEquals(StopReason.EndTurn, stopOf(events))
        }

    @Test
    fun aToolThatBreaksIsAFailedResultNotAFailedTurn() =
        runTest {
            val broken =
                object : Tool {
                    override val spec =
                        ToolSpec(
                            "broken",
                            "",
                            JsonObject(emptyMap()),
                            deferred = false,
                            Risk.READ_ONLY,
                            Concurrency.PARALLEL,
                        )

                    override fun subject(input: JsonElement): String = ""

                    override suspend fun call(
                        input: JsonElement,
                        cx: ToolCx,
                    ): ToolOutput = error("boom")
                }
            val json = """{"turn": [{"tool_calls": [{"name": "broken", "input": {}}]}, {"text": "ok"}]}"""
            val opened = open(scripted(json), tools = listOf(broken))

            val events = runTurn(opened, "go")

            assertEquals(listOf(false to "tool broken failed: boom"), toolResults(events))
            assertEquals(StopReason.EndTurn, stopOf(events))
        }

    @Test
    fun aToolsOutputIsArchivedWholeAndStreamedAsItComes() =
        runTest {
            val chatty =
                object : Tool {
                    override val spec =
                        ToolSpec(
                            "chatty",
                            "",
                            JsonObject(emptyMap()),
                            deferred = false,
                            Risk.READ_ONLY,
                            Concurrency.PARALLEL,
                        )

                    override fun subject(input: JsonElement): String = ""

                    override suspend fun call(
                        input: JsonElement,
                        cx: ToolCx,
                    ): ToolOutput {
                        cx.output("half ")
                        return ToolOutput("half whole", isError = false)
                    }
                }
            val json = """{"turn": [{"tool_calls": [{"name": "chatty", "input": {}}]}, {"text": "ok"}]}"""
            val opened = open(scripted(json), tools = listOf(chatty))

            val events = runTurn(opened, "go")
            val done = events.filterIsInstance<Event.ToolCallDone>().single()
            val archived = checkNotNull(done.result.archive)

            assertEquals(listOf("half "), events.filterIsInstance<Event.ToolCallOutput>().map { it.delta })
            assertEquals("half whole", opened.store.get(archived.id).decodeToString())
            assertEquals(archived.bytes, done.result.bytes)
            assertEquals(
                mapOf(done.callId to archived),
                History.of(opened.store.rolloutRead(opened.session.id).events).archives,
            )
        }

    @Test
    fun anApprovalNobodyWaitsForIsANotice() =
        runTest {
            val opened = open(scenario("text_only"))
            opened.session.events.receive()
            val call = cox.protocol.CallId.new()

            opened.session.submit(Submission.Approve(call, Decision.Allow))

            assertEquals(
                Event.Notice(Level.WARN, "no approval pending for call $call"),
                opened.session.events.receive(),
            )
        }

    /** What the model saw is indexed for session search: the user's text, the tool results and the answer. */
    @Test
    fun theLoopIndexesWhatTheModelSaw() =
        runTest {
            val opened = open(scenario("one_tool"))
            runTurn(opened, "say hi")
            val id = opened.session.id
            assertEquals(
                listOf(
                    MemoryStore.Indexed(id, 1, "say hi"),
                    MemoryStore.Indexed(id, 1, "hi"),
                    MemoryStore.Indexed(id, 1, "done"),
                ),
                opened.store.recorded().indexed,
            )
        }

    @Test
    fun aSubmissionThisVersionCannotServeSaysSo() =
        runTest {
            val opened = open(scenario("text_only"))
            opened.session.events.receive()

            opened.session.submit(Submission.Rename("name"))

            assertEquals(Event.Notice(Level.WARN, "Rename is not supported yet"), opened.session.events.receive())
        }
}
