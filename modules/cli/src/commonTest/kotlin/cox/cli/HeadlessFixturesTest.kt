package cox.cli

import cox.protocol.ApprovalPolicy
import cox.protocol.Config
import cox.protocol.CoreError
import cox.protocol.Event
import cox.protocol.StopReason
import cox.protocol.TurnId
import cox.provider.Credentials
import cox.provider.testkit.FakeTransport
import cox.provider.testkit.Scenario
import cox.provider.testkit.Scripted
import cox.sandbox.testkit.FakeCommandRunner
import cox.sandbox.testkit.FakeConfinedFiles
import cox.sandbox.testkit.FakeHost
import cox.sandbox.testkit.FakeRun
import cox.sandbox.testkit.FakeTree
import cox.session.Machine
import cox.session.Places
import cox.session.SessionSpec
import cox.session.ShellParts
import cox.session.StandIns
import cox.session.openSession
import cox.store.testkit.withHome
import cox.tools.BashHost
import cox.tools.shell.ShellHost
import cox.tools.shell.ShellLookup
import kotlinx.io.files.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val WORK = "/work"

private object NoShells : ShellLookup {
    override fun isFile(path: String): Boolean = false

    override fun onPath(name: String): String? = null
}

/**
 * The output contract of `cox run`, held on every target without a real shell or disk: each case of `fixtures/run` on a
 * session over fakes. `RunFixturesTest` runs the same cases through the command line where that is built.
 */
class HeadlessFixturesTest {
    @Test
    fun everyOwnCaseHolds() {
        val cases = ownRunCases()
        assertTrue(cases.isNotEmpty())
        for (case in cases) {
            withHome { home ->
                val console = RecordingConsole()
                val exit = run(case, home, console)
                case.check(exit, console)
            }
        }
    }

    @Test
    fun anErrorTheRunGotPastIsAWarning() {
        val outcome = Outcome()
        outcome.fold(Event.Error(CoreError.Config("tiers", "first"), fatal = false))
        outcome.fold(Event.TurnDone(TurnId.new(), StopReason.EndTurn))
        val clean = RecordingConsole().also { explain(outcome, it) }
        assertEquals(listOf("cox: warning: ${CoreError.Config("tiers", "first").describe()}"), clean.err)
        assertEquals(emptyList(), clean.out)

        outcome.fold(Event.Error(CoreError.Config("tiers", "last"), fatal = true))
        val failed = RecordingConsole().also { explain(outcome, it) }
        assertEquals(clean.err + "Error: ${CoreError.Config("tiers", "last").describe()}", failed.err)
    }

    private suspend fun run(
        case: TrycmdCase,
        home: Path,
        console: Console,
    ): Int =
        guarded(console) { detached ->
            val flags = flags(case)
            val asked =
                Asked(
                    prompt = flags.getValue("-p"),
                    format = outputFormat(flags["--output-format"]),
                    schema = flags["--json-schema"]?.let { AnswerSchema.parse(it, RunFixtures.files.getValue(it)) },
                )
            val config = Config().let { it.copy(permissions = it.permissions.copy(approval = ApprovalPolicy.NEVER)) }
            val provider = Scripted(scenario(case))
            val spec = SessionSpec(config, Places(WORK, home), standIns = StandIns(provider = provider))
            headless(openSession(spec, machine(), Credentials({ null }, { null }), detached), asked, console) { null }
        }

    // The fixtures use `run` and these three flags; a case with any other would not test what it says, so it fails.
    private fun flags(case: TrycmdCase): Map<String, String> {
        assertEquals("run", case.args.first(), case.name)
        val flags =
            case.args
                .drop(1)
                .chunked(2)
                .associate { (flag, value) -> flag to value }
        assertEquals(emptySet(), flags.keys - setOf("-p", "--output-format", "--json-schema"), case.name)
        return flags
    }

    private fun scenario(case: TrycmdCase): Scenario {
        val twin = case.env.getValue("COX_SCENARIO").replace(".toml", ".json")
        return Scenario.parse(RunFixtures.files.getValue(twin))
    }

    private fun machine(): Machine {
        val tree = FakeTree().dir(WORK)
        return Machine(
            http = FakeTransport(),
            parser = null,
            host = FakeHost.MAC,
            files = FakeConfinedFiles(tree),
            shell = ShellParts(FakeCommandRunner { FakeRun() }, tree, BashHost(ShellHost.UNIX, NoShells, emptyMap())),
        )
    }
}
