package cox.cli

import cli.Parsed
import cli.Settings
import cli.parse
import cox.store.testkit.withHome
import cox.target.LaunchCommand
import cox.target.Tty
import kotlinx.io.files.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val PROMPT = "ZEBRA-PROMPT-7 do the thing"
private const val BAD_ARGV = 97

private fun planOf(
    vararg arguments: String,
    cwd: String = "/work",
): OnTarget {
    val parsed = parse(coxCommand(), arguments.toList(), Settings(BIN))
    check(parsed is Parsed.Run) { "$parsed" }
    return plan(parsed.matches, cwd)
}

/** Stands in for the launcher: records what it was asked to start and plays the remote `cox run`. */
private class FakeTarget(
    private val code: Int = EXIT_OK,
) : TargetRunner {
    var started: LaunchCommand? = null
    var firstLine: String? = null

    override suspend fun run(
        command: LaunchCommand,
        input: (suspend () -> String?)?,
        console: Console,
    ): Int {
        started = command
        firstLine = input?.invoke()
        if (code != EXIT_OK) console.err("unexpected argv") else console.out("got it")
        return code
    }
}

private fun Scratch.rig(
    launcherKey: String,
    target: String,
) {
    val launcher = Path(home, "bin", "launcher")
    write(launcher, "")
    write(
        Path(home, "config.toml"),
        "[launchers]\n$launcherKey = \"$launcher\"\n[targets.ci]\ntarget = \"$target\"\ncwd = \"$cwd\"\n",
    )
}

private fun Scratch.on(
    fake: FakeTarget,
    vararg extra: String,
): Ran {
    val console = RecordingConsole()
    val environment = mapOf("COX_HOME" to home.toString(), "HOME" to home.toString())
    val host = Host(console, environment, cwd, devices = Devices(targets = fake))
    val exit = runBlockingTest { runCli(listOf("run", "--on", "ci", "-p", PROMPT) + extra, host) }
    return Ran(exit, console.out, console.err)
}

/** `--on`, from the archive's `on_target.rs` and `tests/run_on_target.rs`. */
class OnTargetTest {
    @Test
    fun aWindowsCwdReachesTheRemoteCommandLineWhole() {
        assertEquals(listOf("cox", "--cwd", "C:\\srv\\app"), planOf("--on", "ssh:winbox", cwd = "C:\\srv\\app").remote)
    }

    @Test
    fun tuiOnATargetAsksForATty() {
        val plan = planOf("--on", "lima:dev", "--model", "m1")
        assertEquals(Tty.Yes, plan.tty)
        assertEquals(listOf("cox", "--cwd", "/work", "--model", "m1"), plan.remote)
        assertNull(plan.prompt)
    }

    @Test
    fun runOnATargetKeepsThePromptOffTheCommandLine() {
        val plan =
            planOf(
                "run",
                "--on",
                "docker:ci",
                "-p",
                "fix; rm -rf /",
                "--max-turns",
                "3",
                "--output-format",
                "stream-json",
                "--sandbox",
                "workspace-write",
            )
        assertEquals(Tty.No, plan.tty)
        assertEquals("fix; rm -rf /", plan.prompt)
        assertEquals(
            listOf(
                "cox",
                "--cwd",
                "/work",
                "--sandbox",
                "workspace-write",
                "run",
                "--prompt-stdin",
                "--max-turns",
                "3",
                "--output-format",
                "stream-json",
            ),
            plan.remote,
        )
    }

    @Test
    fun resumeAndContinueAreForwarded() {
        assertEquals(listOf("--resume", "s1"), planOf("--on", "a:b", "--resume", "s1").remote.takeLast(2))
        assertEquals("--continue", planOf("run", "--on", "a:b", "-p", "x", "--continue").remote.last())
    }

    @Test
    fun flagsOutsideTheAllowListAreRefusedByName() {
        val refused = assertFailsWith<Refused> { planOf("run", "--on", "a:b", "-p", "x", "--cwd", "/tmp", "--deep") }
        val message = refused.message.orEmpty()
        assertTrue("--cwd" in message && "--deep" in message, message)
        assertFailsWith<Refused> { planOf("--on", "a:b", "first prompt") }
    }

    @Test
    fun otherSubcommandsAndAMissingPromptAreRefused() {
        assertFailsWith<Refused> { planOf("--on", "a:b", "stats") }
        assertFailsWith<Refused> { planOf("--on", "a:b", "run") }
    }

    @Test
    fun runOnTargetSendsThePromptOverStdin() =
        withHome { root ->
            val scratch = Scratch(root)
            scratch.rig("docker", "docker:ci")
            val fake = FakeTarget()
            val ran = scratch.on(fake)
            assertEquals(EXIT_OK, ran.exit, "${ran.err}")
            assertEquals(listOf("got it"), ran.out)
            val args = checkNotNull(fake.started).args
            assertTrue(args.none { "ZEBRA" in it }, "the prompt reached the command line: $args")
            assertTrue("--prompt-stdin" in args, "$args")
            assertEquals(scratch.cwd.toString(), args[args.indexOf("--cwd") + 1])
            assertEquals(PROMPT, Json.parseToJsonElement(checkNotNull(fake.firstLine)).jsonPrimitive.content)
        }

    @Test
    fun runOnTargetReturnsTheRemoteExitCode() =
        withHome { root ->
            val scratch = Scratch(root)
            scratch.rig("ssh", "ssh:ci")
            val ran = scratch.on(FakeTarget(BAD_ARGV))
            assertEquals(BAD_ARGV, ran.exit)
            assertEquals(listOf("unexpected argv"), ran.err)
        }

    @Test
    fun runOnTargetRefusesAFlagItDoesNotForward() =
        withHome { root ->
            val scratch = Scratch(root)
            scratch.rig("docker", "docker:ci")
            val fake = FakeTarget()
            val ran = scratch.on(fake, "--provider", "anthropic")
            assertEquals(EXIT_FAILURE, ran.exit)
            assertTrue("--provider" in ran.err.single(), "${ran.err}")
            assertNull(fake.started)
        }
}
