package cox.session

import cox.core.ExecPath
import cox.memory.memoryHome
import cox.protocol.ApprovalPolicy
import cox.protocol.Concurrency
import cox.protocol.Config
import cox.protocol.DecidedBy
import cox.protocol.Decision
import cox.protocol.Effort
import cox.protocol.Event
import cox.protocol.Level
import cox.protocol.Risk
import cox.protocol.SandboxMode
import cox.protocol.Submission
import cox.protocol.TierConfig
import cox.protocol.Tool
import cox.protocol.ToolCx
import cox.protocol.ToolOutput
import cox.protocol.ToolResult
import cox.protocol.ToolSpec
import cox.provider.Credentials
import cox.provider.testkit.FakeTransport
import cox.provider.testkit.Scenario
import cox.provider.testkit.Scripted
import cox.sandbox.testkit.FakeCommandRunner
import cox.sandbox.testkit.FakeConfinedFiles
import cox.sandbox.testkit.FakeHost
import cox.sandbox.testkit.FakeRun
import cox.sandbox.testkit.FakeTree
import cox.store.SqliteStore
import cox.store.testkit.withHome
import cox.tools.BashHost
import cox.tools.ToolSearchTool
import cox.tools.shell.ShellHost
import cox.tools.shell.ShellLookup
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.io.files.Path
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

private const val WORK = "/work"
private val NO_KEY = Credentials({ null }, { null })
private const val USER_HOME = "/home/u"
private const val QUESTION = """{"name":"ask_user","input":{"question":"which env?","options":["staging","prod"]}}"""
private const val HELLO = """{"turn":[{"text":"hello from scripted"}]}"""

/** A tool some other party backs, known only by its name. */
private class Served(
    name: String,
) : Tool {
    override val spec =
        ToolSpec(name, "served", JsonObject(emptyMap()), deferred = false, Risk.READ_ONLY, Concurrency.PARALLEL)

    override fun subject(input: JsonElement): String = ""

    override suspend fun call(
        input: JsonElement,
        cx: ToolCx,
    ): ToolOutput = ToolOutput("served", isError = false)
}

internal object NoShells : ShellLookup {
    override fun isFile(path: String): Boolean = false

    override fun onPath(name: String): String? = null
}

class OpenSessionTest {
    private val tree = FakeTree().dir(WORK)

    private fun machine(
        host: FakeHost,
        shell: Boolean,
    ): Machine =
        Machine(
            http = FakeTransport(),
            parser = null,
            host = host,
            files = FakeConfinedFiles(tree),
            shell =
                if (shell) {
                    ShellParts(FakeCommandRunner { FakeRun() }, tree, BashHost(ShellHost.UNIX, NoShells, emptyMap()))
                } else {
                    null
                },
        )

    private fun spec(
        home: Path,
        config: Config = Config(),
    ): SessionSpec =
        SessionSpec(
            config = config,
            places = Places(WORK, home),
            standIns = StandIns(provider = Scripted(Scenario.parse(HELLO))),
        )

    /** One turn whose model makes [call], then says it is done; the events of it, with [answer] to any question. */
    private suspend fun turnWith(
        home: Path,
        call: String,
        asks: Boolean = false,
        answer: String? = null,
    ): List<Event> {
        val scenario = Scenario.parse("""{"turn":[{"tool_calls":[$call]},{"text":"done"}]}""")
        val spec =
            SessionSpec(
                config = Config(),
                places = Places(WORK, home, userHome = USER_HOME),
                answer = if (asks) null else answer,
                standIns = StandIns(provider = Scripted(scenario), asks = asks),
            )
        val opened = open(spec, machine(FakeHost.MAC, shell = true))
        val seen = mutableListOf<Event>()
        coroutineScope {
            launch {
                for (event in opened.session.events) {
                    seen += event
                    if (event is Event.QuestionAsked) opened.session.submit(Submission.Answer(event.callId, answer))
                }
            }
            opened.session.submit(Submission.UserTurn("go", emptyList(), confirmThink = false))
            opened.close()
        }
        return seen
    }

    // Nothing in these tests starts a detached command, so the test's own scope can stand in for the session's.
    private suspend fun open(
        spec: SessionSpec,
        machine: Machine,
    ): Opened = coroutineScope { openSession(spec, machine, NO_KEY, this) }

    private fun resultOf(events: List<Event>): ToolResult {
        val done = events.filterIsInstance<Event.ToolCallDone>()
        return done.single().result
    }

    @Test
    fun aScriptedTurnRunsThroughTheAssembledSession() =
        withHome { home ->
            val opened = open(spec(home), machine(FakeHost.MAC, shell = true))
            val seen = mutableListOf<Event>()
            coroutineScope {
                launch { for (event in opened.session.events) seen += event }
                opened.session.submit(Submission.UserTurn("hi", emptyList(), confirmThink = false))
                opened.close()
            }
            assertTrue(seen.first() is Event.SessionStarted, "$seen")
            assertTrue(seen.any { it is Event.TurnDone }, "$seen")
            assertTrue(seen.none { it is Event.Notice }, "a host with a sandbox raises no notice: $seen")
            // The workspace defaults to the working directory when the config names no root and git finds none.
            assertEquals(listOf(WORK), opened.config.core.workspaceRoots)
        }

    @Test
    fun aHostWithoutASandboxWarnsAndAsksInsteadOfTrustingIt() =
        withHome { home ->
            val config =
                Config().let {
                    it.copy(
                        permissions = it.permissions.copy(approval = ApprovalPolicy.ON_FAILURE),
                    )
                }
            val opened = open(spec(home, config), machine(FakeHost.LINUX_BARE, shell = true))
            opened.session.events.receive()
            val notice = opened.session.events.receive()
            opened.close()
            assertEquals(ApprovalPolicy.ON_REQUEST, opened.config.permissions.approval)
            assertEquals(Level.SECURITY, (notice as Event.Notice).level)
            assertContains(notice.text, "forced to `on-request` (D7)")
        }

    // Without the user's home a deny rule under `~/` expands to nothing, and only the path guard would refuse the call.
    @Test
    fun theUsersHomeReachesTheReadDenyRules() =
        withHome { home ->
            val seen = turnWith(home, """{"name":"read","input":{"path":"$USER_HOME/.ssh/id_rsa"}}""")
            val decided = seen.filterIsInstance<Event.ApprovalDecided>().single()
            assertEquals(DecidedBy.RULE, decided.by)
            assertIs<Decision.Deny>(decided.decision)
        }

    @Test
    fun aQuestionReachesASurfaceThatCanAnswerIt() =
        withHome { home ->
            val seen = turnWith(home, QUESTION, asks = true, answer = "staging")
            assertEquals("which env?", seen.filterIsInstance<Event.QuestionAsked>().single().question)
            assertEquals("staging", resultOf(seen).visible)
        }

    @Test
    fun aHeadlessQuestionTakesTheFixedAnswerOrFails() =
        withHome { home ->
            val fixed = turnWith(home, QUESTION, answer = "prod")
            val none = turnWith(home, QUESTION)
            assertTrue((fixed + none).none { it is Event.QuestionAsked }, "nobody is there to ask")
            assertEquals("prod", resultOf(fixed).visible)
            assertFalse(resultOf(none).ok)
        }

    @Test
    fun theSandboxSwitchedOffIsAnnouncedOnOpen() =
        withHome { home ->
            val config = Config().let { it.copy(sandbox = it.sandbox.copy(mode = SandboxMode.DANGER_FULL_ACCESS)) }
            val opened = open(spec(home, config), machine(FakeHost.MAC, shell = true))
            opened.session.events.receive()
            val banner = opened.session.events.receive()
            opened.close()
            assertEquals(Event.Notice(Level.SECURITY, ExecPath.DANGER_FULL_ACCESS), banner)
        }

    @Test
    fun aHostWithNoShellHasNothingToConfineAndSaysNothing() =
        withHome { home ->
            val opened = open(spec(home), machine(FakeHost.WINDOWS, shell = false))
            opened.close()
            val seen = mutableListOf<Event>()
            for (event in opened.session.events) seen += event
            assertTrue(seen.none { it is Event.Notice }, "$seen")
        }

    @Test
    fun aClosedSessionReopensFromItsRollout() =
        withHome { home ->
            val first = open(spec(home), machine(FakeHost.MAC, shell = false))
            first.close()
            val again =
                SessionSpec(
                    Config(),
                    Places(WORK, home),
                    origin = Origin.Resume(first.session.id),
                    standIns = StandIns(provider = Scripted(Scenario.parse(HELLO))),
                )
            val reopened = open(again, machine(FakeHost.MAC, shell = false))
            assertEquals(first.session.id, reopened.session.id)
            reopened.close()
        }

    @Test
    fun servedToolsTakeThePlaceOfTheBuiltInOnesOfTheirNames() =
        withHome { home ->
            val store = SqliteStore.open(home)
            try {
                // `read` replaces the local one; `bash` joins although this machine has no shell.
                val served = listOf(Served("read"), Served("bash"))
                val tools =
                    coroutineScope {
                        val sources = ToolSources(null, store, memoryHome(home, WORK), this, served)
                        builtinTools(machine(FakeHost.MAC, shell = false), sources)
                    }
                val names = tools.map { it.spec.name }
                assertEquals(names.distinct(), names)
                assertSame(served.first(), tools.single { it.spec.name == "read" })
                assertSame(served.last(), tools.single { it.spec.name == "bash" })
                assertIs<ToolSearchTool>(tools.last())
            } finally {
                store.close()
            }
        }

    /** A config written while Jev was built in still opens, on the default tier, and says why. */
    @Test
    fun aTierOnTypesafeWithoutItsPluginMovesToTheDefaultTierWithANotice() =
        withHome { home ->
            val config =
                Config().let {
                    val tiers = it.tiers
                    val typesafe = TierConfig("typesafe", "jev-latest", Effort.LOW, maxTokens = 1)
                    it.copy(tiers = tiers.copy(cheap = typesafe, code = typesafe.copy(effort = Effort.HIGH)))
                }
            val opened = open(spec(home, config), machine(FakeHost.MAC, shell = false))
            opened.close()
            val defaults = Config().tiers
            assertEquals(
                defaults.code.provider to defaults.code.model,
                opened.config.tiers.code.let {
                    it.provider to
                        it.model
                },
            )
            assertEquals(
                defaults.cheap.provider to defaults.cheap.model,
                opened.config.tiers.cheap.let {
                    it.provider to
                        it.model
                },
            )
            // The tier's own knobs stay the user's.
            assertEquals(
                Effort.HIGH to 1,
                opened.config.tiers.code
                    .let { it.effort to it.maxTokens },
            )
            assertEquals(
                listOf("Jev moved to a plugin: build `plugins/jev` and run `cox plugin install <dir>`"),
                opened.warnings,
            )
        }

    @Test
    fun anUnknownProviderLeavesNothingOpen() =
        withHome { home ->
            val config = Config().let { it.copy(tiers = it.tiers.copy(code = it.tiers.code.copy(provider = "weird"))) }
            val bad = SessionSpec(config, Places(WORK, home))
            assertFailsWith<SessionException> { open(bad, machine(FakeHost.MAC, shell = false)) }
            // The store it never opened is still free for the next session.
            open(spec(home), machine(FakeHost.MAC, shell = false)).close()
        }
}
