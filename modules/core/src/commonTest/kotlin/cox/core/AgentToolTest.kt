package cox.core

import cox.protocol.CallId
import cox.protocol.Decision
import cox.protocol.Event
import cox.protocol.Hook
import cox.protocol.HookEvent
import cox.protocol.HookOutcome
import cox.protocol.Job
import cox.protocol.Level
import cox.protocol.PermissionMode
import cox.protocol.PermissionsConfig
import cox.protocol.ProviderError
import cox.protocol.ProviderEvent
import cox.protocol.Request
import cox.protocol.Risk
import cox.protocol.SessionId
import cox.protocol.StopReason
import cox.protocol.Submission
import cox.protocol.Tier
import cox.protocol.Tool
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

private typealias ScriptedReply = suspend FlowCollector<ProviderEvent>.(Request) -> Unit

private val WORKER = SubagentPreset("worker", "Does a task.", "You are a worker.")
private val READER = SubagentPreset("reader", "Reads.", "You are a reader.", tools = listOf("Echo"), tier = Tier.CHEAP)
private const val TASK = """{"preset":"worker","task":"the task"}"""
private const val READ_TASK = """{"preset":"reader","task":"the task"}"""
private const val MAKE = """{"cmd":"make"}"""
private const val CENT = 0.01

private fun calls(vararg calls: Pair<String, String>): ScriptedReply =
    {
        calls.forEach { (tool, input) ->
            emit(ProviderEvent.ToolUseStart(CallId.new(), tool))
            emit(ProviderEvent.ToolUseInputDelta(input))
            emit(ProviderEvent.ToolUseEnd)
        }
        emit(usage())
    }

private suspend fun Opened.nextApproval(): Event.ApprovalRequired =
    session.events
        .until { it is Event.ApprovalRequired }
        .last() as Event.ApprovalRequired

private fun says(
    text: String,
    costUsd: Double = 0.0,
): ScriptedReply = { say(text, costUsd) }

/** The `agent` tool over the loop's own test tools: what a subagent gets, what it may do and what comes back. */
class AgentToolTest {
    private val agents = AgentTool(listOf(WORKER, READER))

    private fun tools(): List<Tool> = STUB_TOOLS + agents

    private suspend fun childOf(opened: Opened): SessionId =
        opened.store
            .recorded()
            .sessions
            .single { it.parentId == opened.session.id }
            .id

    private fun mode(mode: PermissionMode) = testConfig().copy(permissions = PermissionsConfig(mode = mode))

    @Test
    fun onlyTheAnswerComesBack() =
        runTest {
            val provider =
                Staged(
                    calls("agent" to READ_TASK),
                    calls("echo" to """{"text":"a long file"}"""),
                    says("it is in a.kt:3"),
                    says("done"),
                )
            val opened = open(provider, tools = tools())

            val events = runTurn(opened, "where is it?")

            assertEquals(listOf(true to "it is in a.kt:3"), toolResults(events))
            val (first, second, last) = provider.requests.drop(1)
            // Its own context: the task and nothing of the parent's conversation, and the other way round.
            assertEquals(1, first.messages.size)
            assertTrue("the task" in "${first.messages}" && "where is it?" !in "${first.messages}", "$first")
            assertTrue(first.system.any { "You are a reader." in it.text })
            assertTrue("a long file" in "${second.messages}" && "a long file" !in "${last.messages}")
            assertEquals(listOf("echo"), first.tools.map { it.name })
            assertEquals(Tier.CHEAP to Job.Agent, first.tier to first.job)
            assertEquals(1, events.count<Event.TaskCreated>())
            assertEquals(1, events.count<Event.TaskCompleted>())
            val row =
                opened.store
                    .recorded()
                    .sessions
                    .single { it.parentId == opened.session.id }
            assertEquals("reader-1", row.subagent)
            val rollout = opened.store.rolloutRead(row.id).events
            assertEquals(StopReason.EndTurn, (rollout.last() as Event.TurnDone).stop)
        }

    @Test
    fun aSubagentCannotStartAnother() =
        runTest {
            val provider = Staged(calls("agent" to TASK), calls("agent" to TASK), says("no"), says("done"))
            val opened = open(provider, mode(PermissionMode.BYPASS), tools())

            val events = runTurn(opened, "go")

            assertEquals(listOf(true to "no"), toolResults(events))
            assertEquals(listOf(true to "unknown tool agent"), toolResultsIn(provider.requests[2].messages))
        }

    @Test
    fun aPresetCannotNameAToolTheParentLacks() =
        runTest {
            val odd = AgentTool(listOf(SubagentPreset("odd", "d", "p", tools = listOf("bash", "agent", "ask_user"))))
            val provider = Staged(calls("agent" to """{"preset":"odd","task":"t"}"""), says("ok"))
            val opened = open(provider, mode(PermissionMode.BYPASS), STUB_TOOLS + odd)

            val (ok, text) = toolResults(runTurn(opened, "go")).single()

            assertFalse(ok)
            assertTrue("none of the tools of `odd`" in text, text)
        }

    @Test
    fun aModeWiderThanTheParentsIsNotGiven() =
        runTest {
            val bold = AgentTool(listOf(WORKER.copy(tools = listOf("echo", "shell"), mode = PermissionMode.BYPASS)))
            val provider = Staged(calls("agent" to TASK), calls("shell" to MAKE), says("asked"), says("done"))
            val opened = open(provider, tools = STUB_TOOLS + bold)
            val running = turn(opened.session, "go")

            // The `agent` call itself, then the subagent's own command: `bypass` would have run it unasked.
            val start = opened.nextApproval()
            assertEquals("agent" to Risk.EXEC, start.call.name to start.call.risk)
            opened.session.submit(Submission.Approve(start.call.id, Decision.Allow))
            val until = opened.session.events.until { it is Event.ApprovalRequired || it is Event.TurnDone }
            val asked = assertIs<Event.ApprovalRequired>(until.last(), "the subagent ran a command nobody allowed")
            assertEquals("shell" to "worker-1", asked.call.name to asked.source?.agent)
            assertTrue(until.filterIsInstance<Event.Notice>().any { "asks for the Bypass mode" in it.text }, "$until")
            opened.session.submit(Submission.Approve(asked.call.id, Decision.Deny("no")))
            opened.session.events.drain()
            running.join()

            assertEquals(listOf(true to "permission denied: no"), toolResultsIn(provider.requests[2].messages))
        }

    @Test
    fun narrowingTheParentNarrowsTheSubagentAtWork() =
        runTest {
            lateinit var opened: Opened
            val narrowed: ScriptedReply = {
                opened.session.submit(Submission.SetPermissionMode(PermissionMode.PLAN))
                calls("shell" to MAKE).invoke(this, it)
            }
            val provider = Staged(calls("agent" to TASK), narrowed, says("refused"), says("done"))
            opened = open(provider, mode(PermissionMode.BYPASS), tools())

            runTurn(opened, "go")

            val (failed, text) = toolResultsIn(provider.requests[2].messages).single()
            assertTrue(failed)
            assertTrue("plan mode" in text, text)
        }

    @Test
    fun planModeLetsOnlyAReaderStart() =
        runTest {
            val provider = Staged(calls("agent" to TASK, "agent" to READ_TASK), says("read"), says("done"))
            val opened = open(provider, mode(PermissionMode.PLAN), tools())

            val (worker, reader) = toolResults(runTurn(opened, "go"))

            assertTrue("plan mode" in worker.second, worker.second)
            assertEquals(true to "read", reader)
        }

    @Test
    fun theParentsDenyRulesAndHooksHoldForTheSubagent() =
        runTest {
            val heard = ArrayList<HookEvent>()
            val hook =
                object : Hook {
                    override fun interested(event: HookEvent): Boolean = true

                    override suspend fun run(
                        event: HookEvent,
                        payload: JsonElement,
                    ): HookOutcome {
                        heard += event
                        val blocked = event == HookEvent.PRE_TOOL_USE && "touch" in "$payload"
                        return if (blocked) HookOutcome.Block("frozen") else HookOutcome.Continue
                    }
                }
            val rules = PermissionsConfig(mode = PermissionMode.BYPASS, deny = listOf("Shell(make)"))
            val provider =
                Staged(
                    calls("agent" to TASK),
                    calls("shell" to MAKE, "touch" to """{"path":"a"}"""),
                    says("neither"),
                    says("done"),
                )
            val opened = open(provider, testConfig().copy(permissions = rules), tools()) { copy(hook = hook) }

            runTurn(opened, "go")

            val (shell, touch) = toolResultsIn(provider.requests[2].messages)
            assertTrue("denied by rule" in shell.second, shell.second)
            assertEquals("blocked by hook: frozen", touch.second)
            // One session start, prompt and stop, the person's; the subagent has events of its own.
            val once = listOf(HookEvent.SESSION_START, HookEvent.USER_PROMPT_SUBMIT, HookEvent.STOP)
            (once + HookEvent.SUBAGENT_START + HookEvent.SUBAGENT_STOP).forEach { event ->
                assertEquals(1, heard.count { it == event }, "$event in $heard")
            }
        }

    @Test
    fun aGrantGivenToASubagentIsNotTheParents() =
        runTest {
            val provider =
                Staged(
                    calls("agent" to TASK),
                    calls("shell" to MAKE),
                    calls("shell" to MAKE),
                    says("built"),
                    says("done"),
                )
            val opened = open(provider, tools = tools())
            val running = turn(opened.session, "go")
            val start = opened.nextApproval()
            opened.session.submit(Submission.Approve(start.call.id, Decision.Allow))
            val asked = opened.nextApproval()
            opened.session.submit(Submission.Approve(asked.call.id, Decision.AllowForSession))

            val rest = opened.session.events.drain()
            running.join()

            // It held for the subagent's second call and ended with it.
            assertEquals(0, rest.count<Event.ApprovalRequired>())
            assertEquals(emptyList(), opened.session.grants())
            val resumed = History.of(opened.store.rolloutRead(opened.session.id).events)
            assertEquals(emptyList(), resumed.grants)
            val inRollout = opened.store.rolloutRead(childOf(opened)).events
            val own = inRollout.filterIsInstance<Event.ApprovalRequired>().single()
            assertNotEquals(asked.call.id, own.call.id)
        }

    @Test
    fun theParentsGrantsAreNotTheSubagents() =
        runTest {
            val provider =
                Staged(
                    calls("shell" to MAKE),
                    says("built"),
                    calls("agent" to TASK),
                    calls("shell" to MAKE),
                    says("asked"),
                    says("done"),
                )
            val opened = open(provider, tools = tools())
            val first = turn(opened.session, "build")
            val mine = opened.nextApproval()
            opened.session.submit(Submission.Approve(mine.call.id, Decision.AllowForSession))
            opened.session.events.drain()
            first.join()
            val second = turn(opened.session, "go")
            val start = opened.nextApproval()
            opened.session.submit(Submission.Approve(start.call.id, Decision.Allow))

            val next =
                opened.session.events
                    .until { it is Event.ApprovalRequired || it is Event.TurnDone }
                    .last()

            val asked = assertIs<Event.ApprovalRequired>(next, "the subagent used a grant given to its parent")
            opened.session.submit(Submission.Approve(asked.call.id, Decision.Allow))
            opened.session.events.drain()
            second.join()
        }

    @Test
    fun theCallCapStopsItAndSaysSo() =
        runTest {
            val config = testConfig().let { it.copy(core = it.core.copy(maxTurns = 2)) }
            val echo = calls("echo" to """{"text":"x"}""")
            val telling: ScriptedReply = {
                emit(ProviderEvent.TextDelta("so far"))
                echo(it)
            }
            val provider = Staged(calls("agent" to READ_TASK), telling, echo, says("done"))
            val opened = open(provider, config, tools())

            val (ok, text) = toolResults(runTurn(opened, "go")).single()

            assertTrue(ok && "stopped at its limit of 2 calls" in text && "so far" in text, text)
        }

    @Test
    fun itStopsAtItsBudgetAndTheParentPays() =
        runTest {
            val echo: ScriptedReply = {
                emit(ProviderEvent.ToolUseStart(CallId.new(), "echo"))
                emit(ProviderEvent.ToolUseInputDelta("""{"text":"x"}"""))
                emit(ProviderEvent.ToolUseEnd)
                emit(usage(CENT))
            }
            val config = testConfig().let { it.copy(budget = it.budget.copy(sessionUsd = 2 * CENT)) }
            val input = """{"preset":"worker","task":"t","budget_usd":0.01}"""
            val again = """{"preset":"worker","task":"t","budget_usd":5}"""
            val provider = Staged(calls("agent" to input), echo, calls("agent" to again), echo)
            val opened = open(provider, config.copy(permissions = PermissionsConfig(PermissionMode.BYPASS)), tools())

            val events = runTurn(opened, "go")

            val (first, second) = toolResults(events)
            assertTrue("stopped at its budget of \$0.01" in first.second, first.second)
            // The second asked for five dollars and got the cent that was left, which ends the parent's turn too.
            assertTrue("stopped at its budget of \$0.01" in second.second, second.second)
            assertEquals(StopReason.Budget, stopOf(events))
            assertEquals(listOf(CENT, CENT), events.filterIsInstance<Event.TaskCompleted>().map { it.costUsd })
        }

    @Test
    fun subagentsStartedTogetherShareWhatIsLeft() =
        runTest {
            val config = testConfig().let { it.copy(budget = it.budget.copy(sessionUsd = CENT)) }
            val all = """{"preset":"reader","task":"t","budget_usd":0.01}"""
            val opened = open(Staged(calls("agent" to all, "agent" to all), says("a"), says("done")), config, tools())

            val results = toolResults(runTurn(opened, "go"))

            assertEquals(listOf("a"), results.filter { it.first }.map { it.second })
            assertTrue("no budget left" in results.single { !it.first }.second, "$results")
        }

    @Test
    fun noMoreThanTheConfiguredNumberRunAtOnce() =
        runTest {
            val config = testConfig().let { it.copy(core = it.core.copy(maxConcurrentSubagents = 1)) }
            val both = calls("agent" to READ_TASK, "agent" to READ_TASK)
            val one = calls("agent" to READ_TASK)
            val opened = open(Staged(both, says("a"), one, says("b"), says("done")), config, tools())

            val results = toolResults(runTurn(opened, "go"))

            assertEquals(listOf("a", "b"), results.filter { it.first }.map { it.second })
            assertTrue("1 of at most 1 subagents" in results.single { !it.first }.second, "$results")
        }

    @Test
    fun aDeeperTierThanTheParentsIsNotGiven() =
        runTest {
            val deep = AgentTool(listOf(READER.copy(tier = Tier.THINK)))
            val provider = Staged(calls("agent" to READ_TASK), says("a"), says("done"))
            val opened = open(provider, tools = STUB_TOOLS + deep)

            val events = runTurn(opened, "go")

            assertEquals(Tier.CODE, provider.requests[1].tier)
            val notices = events.filterIsInstance<Event.Notice>().filter { it.level == Level.INFO }
            assertTrue(notices.any { "Think tier" in it.text }, "$notices")
        }

    @Test
    fun anInterruptStopsTheSubagentAndWithdrawsItsPrompt() =
        runTest {
            val provider = Staged(calls("agent" to TASK), calls("shell" to MAKE))
            val opened = open(provider, tools = tools())
            val running = turn(opened.session, "go")
            val start = opened.nextApproval()
            opened.session.submit(Submission.Approve(start.call.id, Decision.Allow))
            val asked = opened.nextApproval()

            opened.session.interrupt()
            val rest = opened.session.events.drain()
            running.join()

            assertEquals(StopReason.Interrupted, stopOf(rest))
            val decided = rest.filterIsInstance<Event.ApprovalDecided>().single { it.callId == asked.call.id }
            assertEquals(Decision.Deny("interrupted"), decided.decision)
            assertEquals(1, rest.count<Event.TaskCompleted>())
            val child = opened.store.rolloutRead(childOf(opened)).events
            assertEquals(StopReason.Interrupted, (child.last() as Event.TurnDone).stop)
        }

    @Test
    fun aFailedSubagentIsAFailedCall() =
        runTest {
            val broken: ScriptedReply = { emit(ProviderEvent.Error(ProviderError.Auth)) }
            val opened = open(Staged(calls("agent" to READ_TASK), broken, says("done")), tools = tools())

            val (ok, text) = toolResults(runTurn(opened, "go")).single()

            assertFalse(ok)
            assertTrue(text.startsWith("the subagent failed: "), text)
        }

    @Test
    fun theParentsToolsOutliveTheSubagent() =
        runTest {
            var ended = 0
            val kept =
                object : Tool by Echo {
                    override suspend fun shutdown() {
                        ended += 1
                    }
                }
            val provider = Staged(calls("agent" to READ_TASK), says("a"), says("done"))
            val opened = open(provider, tools = listOf(kept, agents))

            runTurn(opened, "go")

            assertEquals(0, ended)
            opened.session.end()
            assertEquals(1, ended)
        }

    @Test
    fun whatNobodyCanRunIsRefusedByName() =
        runTest {
            val config = mode(PermissionMode.BYPASS)
            val asked = calls("agent" to """{"preset":"nope","task":"t"}""", "agent" to "{}")
            val opened = open(Staged(asked, says("done")), config, tools())

            val (unknown, empty) = toolResults(runTurn(opened, "go"))

            assertTrue("unknown agent preset \"nope\"; available: worker, reader" in unknown.second, unknown.second)
            assertTrue("\"task\"" in empty.second, empty.second)
        }
}
