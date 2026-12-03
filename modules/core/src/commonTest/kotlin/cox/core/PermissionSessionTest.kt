package cox.core

import cox.protocol.ApprovalPolicy
import cox.protocol.CallId
import cox.protocol.Config
import cox.protocol.DecidedBy
import cox.protocol.Decision
import cox.protocol.Event
import cox.protocol.PermissionsConfig
import cox.protocol.ProviderEvent
import cox.protocol.Risk
import cox.protocol.SandboxConfig
import cox.protocol.SandboxMode
import cox.protocol.Submission
import cox.protocol.Why
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The engine inside a session: compiled at the start, judging with the session's sandbox mode and home. */
class PermissionSessionTest {
    private fun callThenDone(
        tool: String,
        input: String,
    ): Staged =
        Staged(
            {
                emit(ProviderEvent.ToolUseStart(CallId.new(), tool))
                emit(ProviderEvent.ToolUseInputDelta(input))
                emit(ProviderEvent.ToolUseEnd)
                emit(usage())
            },
            { say("done") },
        )

    private fun config(
        permissions: PermissionsConfig = PermissionsConfig(),
        sandbox: SandboxMode = SandboxMode.WORKSPACE_WRITE,
    ): Config = testConfig().copy(permissions = permissions, sandbox = SandboxConfig(mode = sandbox))

    @Test
    fun aRuleThatDoesNotParseStopsTheSessionBeforeItStarts() =
        runTest {
            val store = MemoryStore()
            val broken = config(PermissionsConfig(allow = listOf("Bash(")))
            val setup = SessionSetup(broken, callThenDone("shell", "{}"), STUB_TOOLS, store, store, CWD)
            val error = assertFailsWith<PermissionConfigException> { Session.open(setup) }
            assertEquals("permissions.allow", error.error.key)
        }

    @Test
    fun onFailureRunsAnExecCallInTheSandboxWithoutAsking() =
        runTest {
            val store = MemoryStore()
            val provider = callThenDone("shell", """{"cmd":"make build"}""")
            val trusting = config(PermissionsConfig(approval = ApprovalPolicy.ON_FAILURE))
            val setup = SessionSetup(trusting, provider, STUB_TOOLS, store, store, CWD, confines = true)
            val opened = Opened(Session.open(setup), store, setup)
            val events = runTurn(opened, "build it")
            assertEquals(0, events.count<Event.ApprovalRequired>())
            assertEquals(listOf(true to "ran"), toolResults(events))
        }

    @Test
    fun onFailureAsksWhileNothingConfinesTheCall() =
        runTest {
            val opened =
                open(
                    callThenDone("shell", """{"cmd":"make build"}"""),
                    config(PermissionsConfig(approval = ApprovalPolicy.ON_FAILURE)),
                )
            val running = turn(opened.session, "build it")
            val asked =
                opened.session.events
                    .until { it is Event.ApprovalRequired || it is Event.TurnDone }
                    .last()
            val required = assertIs<Event.ApprovalRequired>(asked, "the call ran with full access and nobody was asked")
            assertEquals(Why.Risk(Risk.EXEC), required.why)
            opened.session.submit(Submission.Approve(required.call.id, Decision.Deny("not today")))
            opened.session.events.drain()
            running.join()
        }

    @Test
    fun onFailureWithoutASandboxAsksFirst() =
        runTest {
            val opened =
                open(
                    callThenDone("shell", """{"cmd":"make build"}"""),
                    config(PermissionsConfig(approval = ApprovalPolicy.ON_FAILURE), SandboxMode.DANGER_FULL_ACCESS),
                )
            val running = turn(opened.session, "build it")
            val asked =
                opened.session.events
                    .until { it is Event.ApprovalRequired }
                    .last()
            val required = assertIs<Event.ApprovalRequired>(asked)
            assertEquals(Why.Risk(Risk.EXEC), required.why)
            opened.session.submit(Submission.Approve(required.call.id, Decision.Deny("not today")))
            opened.session.events.drain()
            running.join()
        }

    @Test
    fun aDenyRuleRefusesTheCallWithoutAsking() =
        runTest {
            val opened =
                open(
                    callThenDone("shell", """{"cmd":"rm -rf build"}"""),
                    config(PermissionsConfig(deny = listOf("shell(rm:*)"))),
                )
            val events = runTurn(opened, "clean")
            val decided = events.filterIsInstance<Event.ApprovalDecided>().single()
            assertEquals(DecidedBy.RULE, decided.by)
            assertEquals(Decision.Deny("denied by rule shell(rm:*)"), decided.decision)
            assertEquals(0, events.count<Event.ApprovalRequired>())
        }

    @Test
    fun theHomeOfTheSetupExpandsTheDefaultReadDenies() =
        runTest {
            val store = MemoryStore()
            val provider = callThenDone("echo", """{"text":"cat /home/u/.ssh/id_rsa"}""")
            val setup = SessionSetup(config(), provider, STUB_TOOLS, store, store, CWD, home = "/home/u")
            val opened = Opened(Session.open(setup), store, setup)
            val events = runTurn(opened, "look")
            val decided = events.filterIsInstance<Event.ApprovalDecided>().single()
            assertEquals(DecidedBy.RULE, decided.by)
            assertTrue(toolResults(events).single().first.not())
        }
}
