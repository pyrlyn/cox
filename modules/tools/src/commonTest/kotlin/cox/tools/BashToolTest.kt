package cox.tools

import cox.protocol.CallId
import cox.protocol.Risk
import cox.protocol.SandboxMode
import cox.protocol.SandboxPolicy
import cox.protocol.Segments
import cox.protocol.SessionId
import cox.protocol.ToolCx
import cox.protocol.ToolError
import cox.protocol.Workspace
import cox.sandbox.ChildCommand
import cox.sandbox.LandlockPlan
import cox.sandbox.Sandbox
import cox.sandbox.testkit.FakeChunk
import cox.sandbox.testkit.FakeCommandRunner
import cox.sandbox.testkit.FakeEnd
import cox.sandbox.testkit.FakeHost
import cox.sandbox.testkit.FakeRun
import cox.sandbox.testkit.FakeTree
import cox.sandbox.testkit.TERMINATED_CODE
import cox.tools.shell.ShellClassifier
import cox.tools.shell.ShellHost
import cox.tools.shell.ShellLookup
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private const val WORKSPACE = "/ws"
private const val SH = "/bin/sh"
private const val SANDBOX_EXEC = "/usr/bin/sandbox-exec"
private const val DENIED_LINE = "touch: /etc/x: Operation not permitted"

private val INSTALLED = setOf(SH, "/bin/zsh", "/opt/homebrew/bin/fish")

private object Shells : ShellLookup {
    override fun isFile(path: String): Boolean = path in INSTALLED

    override fun onPath(name: String): String? = null
}

// What the process around the tool has set: the first two are on the child allowlist, the last two are not.
private val PARENT_ENV =
    mapOf("PATH" to "/usr/bin:/bin", "HOME" to "/home/u", "API_TOKEN" to "placeholder", "GRADLE_OPTS" to "-Xmx1g")

private fun bash(
    command: String,
    more: Map<String, JsonElement> = emptyMap(),
): JsonObject = JsonObject(mapOf("command" to JsonPrimitive(command)) + more)

private fun exits(
    text: String,
    code: Int = 0,
): (ChildCommand) -> FakeRun = { FakeRun(listOf(FakeChunk(text)), FakeEnd.Exit(code)) }

/** One tool over a scripted runner, with what the runner and the surface saw. */
private class Bench(
    detached: CoroutineScope,
    host: FakeHost = FakeHost.MAC,
    family: ShellHost = ShellHost.UNIX,
    script: (ChildCommand) -> FakeRun = exits("ok\r\n"),
) {
    val runner = FakeCommandRunner(script)
    val archive = MapArchive()
    val chunks = mutableListOf<String>()
    val tool =
        BashTool(
            ShellClassifier(parser = null),
            Sandbox(host, FakeTree(homeDir = "/home/u").dir(WORKSPACE)),
            runner,
            BashHost(family, Shells, PARENT_ENV),
            detached,
        )

    fun cx(mode: SandboxMode = SandboxMode.WORKSPACE_WRITE): ToolCx =
        ToolCx(
            session = SessionId.new(),
            call = CallId.new(),
            workspace = Workspace(cwd = WORKSPACE, roots = listOf(WORKSPACE), sandbox = SandboxPolicy(mode = mode)),
            archive = archive,
            output = { chunks += it },
        )
}

private fun TestScope.bench(
    host: FakeHost = FakeHost.MAC,
    family: ShellHost = ShellHost.UNIX,
    script: (ChildCommand) -> FakeRun = exits("ok\r\n"),
) = Bench(backgroundScope, host, family, script)

@OptIn(ExperimentalCoroutinesApi::class)
class BashToolTest {
    @Test
    fun bashStreamsItsOutputAndEndsWithTheExitLine() =
        runTest {
            val bench =
                bench {
                    FakeRun(listOf(FakeChunk("\u001B[32mone\u001B[0m\r\n"), FakeChunk("two\r\n", 300.milliseconds)))
                }
            val out = bench.tool.output(bash("printf 'one\\n'; sleep 0.3; printf 'two\\n'"), bench.cx())
            assertFalse(out.isError, out.text)
            assertEquals(listOf("one\n", "two\n"), bench.chunks)
            assertEquals("one\ntwo\n[exit 0 in 300ms]", out.text)
            assertEquals(buildJsonObject { put("exit_code", 0) }, out.structured)
        }

    @Test
    fun bashEnvIsAnAllowlistAndCwdIsTheWorkspace() =
        runTest {
            val bench = bench()
            bench.tool.output(bash("pwd; env"), bench.cx())
            val command = bench.runner.commands.single()
            assertEquals(WORKSPACE, command.cwd)
            assertEquals(
                mapOf(
                    "PATH" to "/usr/bin:/bin",
                    "HOME" to "/home/u",
                    "NO_COLOR" to "1",
                    "PAGER" to "cat",
                    "GIT_PAGER" to "cat",
                ),
                command.env,
            )
        }

    @Test
    fun bashRunsUnderEverySandboxMode() =
        runTest {
            val line = listOf(SH, "-c", "echo ok")
            val bench = bench()
            for (mode in SandboxMode.entries) {
                val out = bench.tool.output(bash("echo ok"), bench.cx(mode))
                assertEquals("ok\n[exit 0 in 0ms]", out.text, "$mode")
            }
            val (readOnly, workspaceWrite, fullAccess) = bench.runner.commands.map { it.argv }
            assertEquals(line, fullAccess)
            for (confined in listOf(readOnly, workspaceWrite)) {
                assertEquals(SANDBOX_EXEC, confined.first())
                assertEquals(line, confined.takeLast(line.size))
            }
            assertTrue(readOnly != workspaceWrite, "each mode has a profile of its own")
        }

    @Test
    fun theLandlockPlanReachesTheRunner() =
        runTest {
            val bench = bench(host = FakeHost.LINUX_LANDLOCK)
            bench.tool.output(bash("echo ok"), bench.cx())
            val command = bench.runner.commands.single()
            assertEquals(listOf(SH, "-c", "echo ok"), command.argv)
            val plan = assertIs<LandlockPlan>(command.landlock)
            assertTrue(WORKSPACE in plan.writable, "$plan")
            assertFalse(plan.network)
        }

    @Test
    fun bashTimeoutEndsTheRunAndSaysSo() =
        runTest {
            val bench = bench { FakeRun(listOf(FakeChunk("started\r\n")), FakeEnd.Hang) }
            val out = bench.tool.output(bash("sleep 30", mapOf("timeout_s" to JsonPrimitive(1))), bench.cx())
            assertTrue(out.isError)
            assertEquals("started\n[timed out after 1000ms; killed]", out.text)
            assertEquals(buildJsonObject { put("exit_code", TERMINATED_CODE) }, out.structured)
        }

    @Test
    fun withoutATimeoutACommandHasTwoMinutes() =
        runTest {
            val slow = bench { FakeRun(end = FakeEnd.Exit(0, 119.seconds)) }
            assertEquals("[exit 0 in 119000ms]", slow.tool.output(bash("make"), slow.cx()).text)
            for (unset in listOf(JsonPrimitive(0), JsonNull)) {
                val stuck = bench { FakeRun(end = FakeEnd.Hang) }
                val out = stuck.tool.output(bash("make", mapOf("timeout_s" to unset)), stuck.cx())
                assertEquals("[timed out after 120000ms; killed]", out.text)
            }
        }

    // The interrupt is the caller's cancellation: it reaches the runner, which stops the group, and no result is made.
    @Test
    fun cancellingTheCallCancelsTheRun() =
        runTest {
            val bench = bench { FakeRun(listOf(FakeChunk("go\r\n")), FakeEnd.Hang) }
            val call = launch { bench.tool.output(bash("echo go; sleep 30"), bench.cx()) }
            runCurrent()
            assertEquals(listOf("go\n"), bench.chunks)
            call.cancel()
            runCurrent()
            assertEquals(1, bench.runner.cancelled)
        }

    @Test
    fun bashRunsTheCommandLineUnderTheShellItWasWrittenFor() =
        runTest {
            val bench = bench()
            bench.tool.output(bash("echo (echo fish)", mapOf("shell" to JsonPrimitive("fish"))), bench.cx())
            val argv =
                bench.runner.commands
                    .single()
                    .argv
            assertEquals(listOf("/opt/homebrew/bin/fish", "-c", "echo (echo fish)"), argv.takeLast(argv.size - 4))
        }

    @Test
    fun bashRefusesAShellThatIsNotOnTheAllowlist() =
        runTest {
            val bench = bench()
            for (shell in listOf(JsonPrimitive("/tmp/evil"), JsonPrimitive("bash -lc x"), JsonPrimitive(1))) {
                val error = bench.tool.failure(bash("id", mapOf("shell" to shell)), bench.cx())
                assertIs<ToolError.Denied>(error)
                assertTrue(error.why.startsWith("invalid bash input: `shell` must be one of sh, bash"), error.why)
            }
            assertTrue(bench.runner.commands.isEmpty())
        }

    @Test
    fun aShellThatIsNotInstalledIsDeniedByName() =
        runTest {
            val bench = bench()
            val error = bench.tool.failure(bash("ls", mapOf("shell" to JsonPrimitive("nu"))), bench.cx())
            assertEquals(
                ToolError.Denied(
                    "shell `nu` is not installed here (looked in /bin, /usr/bin, /usr/local/bin, /opt/homebrew/bin)",
                ),
                error,
            )
            assertTrue(bench.runner.commands.isEmpty())
        }

    @Test
    fun malformedInputIsDeniedBeforeAnythingRuns() =
        runTest {
            val bench = bench()
            val inputs =
                listOf(
                    JsonPrimitive("ls") to "expected an object",
                    JsonObject(emptyMap()) to "missing or non-string `command`",
                    bash("ls", mapOf("timeout_s" to JsonPrimitive("5"))) to "`timeout_s` must be a whole number",
                    bash("ls", mapOf("timeout_s" to JsonPrimitive(-1))) to "`timeout_s` must be a whole number",
                    bash("ls", mapOf("background" to JsonPrimitive("yes"))) to "`background` must be true or false",
                )
            for ((input, why) in inputs) {
                val error = bench.tool.failure(input, bench.cx())
                assertIs<ToolError.Denied>(error)
                assertTrue(error.why.startsWith("invalid bash input: $why"), error.why)
            }
            assertTrue(bench.runner.commands.isEmpty())
        }

    // Until Windows has a way to start a command, `bash` there is refused with a reason, never started.
    @Test
    fun bashIsNotAvailableOnWindowsYet() =
        runTest {
            val bench = bench(host = FakeHost.WINDOWS, family = ShellHost.WINDOWS)
            for (more in listOf(emptyMap(), mapOf("background" to JsonPrimitive(true)))) {
                val error = bench.tool.failure(bash("echo", more), bench.cx())
                assertEquals(ToolError.Denied("`bash` is not available on Windows yet"), error)
            }
            runCurrent()
            assertTrue(bench.runner.commands.isEmpty())
        }

    @Test
    fun aFailureThatReadsLikeTheSandboxIsReported() =
        runTest {
            val bench = bench(script = exits("  $DENIED_LINE\r\n", code = 1))
            val out = bench.tool.output(bash("touch /etc/x"), bench.cx())
            assertTrue(out.isError)
            assertEquals(
                buildJsonObject {
                    put("exit_code", 1)
                    put("sandbox_denied", DENIED_LINE)
                },
                out.structured,
            )
        }

    @Test
    fun onlyAConfinedFailedRunCanHaveBeenDeniedByTheSandbox() =
        runTest {
            val unconfined = bench(script = exits("$DENIED_LINE\r\n", code = 1))
            val bare = unconfined.tool.output(bash("touch /etc/x"), unconfined.cx(SandboxMode.DANGER_FULL_ACCESS))
            assertEquals(buildJsonObject { put("exit_code", 1) }, bare.structured)

            val noBackend = bench(host = FakeHost.LINUX_BARE, script = exits("$DENIED_LINE\r\n", code = 1))
            val open = noBackend.tool.output(bash("touch /etc/x"), noBackend.cx())
            assertEquals(buildJsonObject { put("exit_code", 1) }, open.structured)

            val passed = bench(script = exits("$DENIED_LINE\r\n"))
            val ok = passed.tool.output(bash("cat log"), passed.cx())
            assertFalse(ok.isError)
            assertEquals(buildJsonObject { put("exit_code", 0) }, ok.structured)

            val stuck = bench { FakeRun(listOf(FakeChunk("$DENIED_LINE\r\n")), FakeEnd.Hang) }
            val killed = stuck.tool.output(bash("touch /etc/x; sleep 300"), stuck.cx())
            assertEquals(buildJsonObject { put("exit_code", TERMINATED_CODE) }, killed.structured)
        }

    @Test
    fun aCommandThatCannotStartIsAnIoFailure() =
        runTest {
            val bench = bench { FakeRun(end = FakeEnd.Fail()) }
            assertEquals(ToolError.Io, bench.tool.failure(bash("ls"), bench.cx()))
        }

    @Test
    fun aBackgroundRunReturnsAtOnceAndArchivesItsOutput() =
        runTest {
            val bench = bench { FakeRun(listOf(FakeChunk("served\r\n", 5.seconds)), FakeEnd.Exit(0)) }
            val cx = bench.cx()
            val out = bench.tool.output(bash("serve", mapOf("background" to JsonPrimitive(true))), cx)
            assertFalse(out.isError)
            val lines = out.text.lines()
            assertTrue(lines.first().startsWith("background task "), out.text)
            assertTrue(lines.first().endsWith(" started: serve"), out.text)
            assertEquals("its output is archived under call ${cx.call} when it finishes", lines.last())
            assertNull(out.structured)
            assertTrue(bench.archive.texts().isEmpty(), "nothing is archived before the command ends")

            // Not advanceUntilIdle: it stops while only background work is left, and the detached run is that.
            advanceTimeBy(5.seconds)
            runCurrent()
            assertEquals(listOf("served\n[exit 0 in 5000ms]"), bench.archive.texts())
            assertTrue(bench.chunks.isEmpty(), "a detached run streams to nobody")
        }

    @Test
    fun aBackgroundRunThatCannotStartLeavesNothingBehind() =
        runTest {
            val bench = bench { FakeRun(end = FakeEnd.Fail()) }
            val out = bench.tool.output(bash("serve", mapOf("background" to JsonPrimitive(true))), bench.cx())
            assertFalse(out.isError)
            runCurrent()
            assertEquals(1, bench.runner.commands.size)
            assertTrue(bench.archive.texts().isEmpty())
        }

    // Without a parser nothing can be vouched for; the rating over a real grammar is tested where the parser exists.
    @Test
    fun riskSubjectAndSegmentsComeFromTheCommandLine() =
        runTest {
            val tool = bench().tool
            assertEquals("ls", tool.subject(bash("ls")))
            assertEquals("", tool.subject(JsonObject(emptyMap())))
            assertEquals(Risk.EXEC, tool.risk(bash("ls")))
            assertEquals(Risk.EXEC, tool.risk(JsonObject(emptyMap())))
            assertEquals(Segments(emptyList(), opaque = true), tool.segments(bash("ls")))
            assertEquals(Risk.EXEC, tool.spec.risk)
            assertTrue("(`sh` by default, or `bash`, `zsh`, `fish`" in tool.spec.description, tool.spec.description)
        }
}
