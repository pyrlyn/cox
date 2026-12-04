package cox.cli

import cox.protocol.Level
import cox.protocol.LinuxBackend
import cox.protocol.PermissionMode
import cox.protocol.SandboxMode
import cox.protocol.SandboxPolicy
import cox.protocol.SessionId
import cox.sandbox.HostOs
import cox.sandbox.HostProbe
import cox.sandbox.Sandbox
import cox.session.hostMachine
import cox.tui.Ask
import cox.tui.Cell
import cox.tui.Msg
import cox.tui.State
import cox.tui.TERMINAL_COLUMNS
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private const val COLUMNS = 80
private const val ROOT = "/work"

/** A host whose backends are whatever the test says. */
private class FakeHost(
    override val os: HostOs,
    private val seatbelt: Boolean = false,
    private val landlock: Boolean = false,
) : HostProbe {
    override fun sandboxExecInstalled() = seatbelt

    override fun bwrapWorks() = false

    override fun landlockSupported() = landlock

    override fun tempDir() = "/tmp"
}

/** The sandbox on [host] with this machine's paths. */
private fun sandbox(host: HostProbe) = Sandbox(host, hostMachine().shell!!.paths)

/** The archive's `status_line.rs` tests of one run and of the sandbox wrap. */
class StatusLineTest {
    private val empty = JsonObject(emptyMap())

    private fun once(
        command: String,
        timeoutMs: Int = 2000,
        input: JsonObject = empty,
        environment: Map<String, String> = mapOf("PATH" to "/usr/bin:/bin"),
    ): String? =
        runBlocking {
            val run = StatusLineRun(listOf("/bin/sh", "-c", command), "/", environment, timeoutMs.milliseconds)
            runStatusLine(run, input, COLUMNS)
        }

    private val workspaceWrite = SandboxPolicy(SandboxMode.WORKSPACE_WRITE, network = true, writable = listOf("/w"))

    @Test
    fun outputIsTheSanitizedFirstLine() {
        assertEquals("hi", once("printf '\\033[31mhi\\033]0;x\\007\\nsecond'"))
    }

    @Test
    fun aTimeoutKillsTheCommandAndBlanksTheRow() {
        val started = TimeSource.Monotonic.markNow()
        assertNull(once("sleep 5; echo late", timeoutMs = 200))
        assertTrue(started.elapsedNow() < 1.seconds, "${started.elapsedNow()}")
    }

    @Test
    fun aNonZeroExitBlanksTheRow() {
        assertNull(once("echo hi; exit 3"))
        assertNull(once("true"), "nothing printed")
    }

    @Test
    fun onlyTheAllowlistAndColumnsReachTheCommand() {
        val environment = mapOf("HOME" to "/nowhere", "OPENAI_API_KEY" to "sk-test")
        assertEquals(
            "/nowhere:none:80",
            once("echo \"\$HOME:\${OPENAI_API_KEY:-none}:\$COLUMNS\"", environment = environment),
        )
    }

    @Test
    fun theInputCarriesClaudeFieldNames() {
        val tui = buildJsonObject { put("model", buildJsonObject { put("display_name", "Sonnet 5") }) }
        val session = SessionId.new()
        val input = statusLineInput(tui, session, "/work/sub", ROOT)
        val echoed = Json.parseToJsonElement(once("cat", input = input)!!).jsonObject
        assertEquals("Sonnet 5", echoed["model"]!!.jsonObject["display_name"]!!.jsonPrimitive.content)
        assertEquals(session.value, echoed["session_id"]!!.jsonPrimitive.content)
        assertEquals("/work/sub", echoed["cwd"]!!.jsonPrimitive.content)
        assertEquals(ROOT, echoed["workspace"]!!.jsonObject["project_dir"]!!.jsonPrimitive.content)
        assertEquals(JsonPrimitive(COX_VERSION), echoed["version"])
    }

    @Test
    fun theCommandRunsReadOnlyAndOfflineUnlessDangerFullAccess() {
        val confined = statusLinePolicy(workspaceWrite)
        assertEquals(SandboxMode.READ_ONLY to false, confined.mode to confined.network)
        assertEquals(emptyList(), confined.writable)
        val full = workspaceWrite.copy(mode = SandboxMode.DANGER_FULL_ACCESS)
        assertEquals(full, statusLinePolicy(full))
    }

    @Test
    fun aHostThatCannotWrapTheCommandNeverRunsItBare() {
        val none = statusLineShell(sandbox(FakeHost(HostOs.OTHER)), workspaceWrite, listOf(ROOT), "echo hi")
        assertEquals(
            "no sandbox backend on this host, so the status line command does not run",
            assertIs<StatusLineShell.Off>(none).why,
        )
        assertIs<StatusLineShell.Off>(statusLineShell(null, workspaceWrite, listOf(ROOT), "echo hi"))
        val landlock = FakeHost(HostOs.LINUX, landlock = true)
        val auto = workspaceWrite.copy(linuxBackend = LinuxBackend.AUTO)
        assertIs<StatusLineShell.Off>(statusLineShell(sandbox(landlock), auto, listOf(ROOT), "echo hi"))
        val full = workspaceWrite.copy(mode = SandboxMode.DANGER_FULL_ACCESS)
        val bare = assertIs<StatusLineShell.Runs>(statusLineShell(null, full, listOf(ROOT), "echo hi"))
        assertEquals(listOf("/bin/sh", "-c", "echo hi"), bare.argv)
    }

    @Test
    fun seatbeltWrapsTheShell() {
        val seatbelt = sandbox(FakeHost(HostOs.MACOS, seatbelt = true))
        val wrapped = statusLineShell(seatbelt, workspaceWrite, listOf(ROOT), "x")
        val argv = assertIs<StatusLineShell.Runs>(wrapped).argv
        assertEquals("/usr/bin/sandbox-exec", argv.first())
        assertEquals(listOf("/bin/sh", "-c", "x"), argv.takeLast(3))
    }

    @Test
    fun theRealSandboxRunsTheCommand() {
        // A host with nothing to confine the command never runs it, so there is nothing to observe there.
        val shell = statusLineShell(sandbox(hostMachine().host), workspaceWrite, listOf("/"), "echo ran")
        if (shell !is StatusLineShell.Runs) return
        val run = StatusLineRun(shell.argv, "/", mapOf("PATH" to "/usr/bin:/bin"), 2.seconds)
        assertEquals("ran", runBlocking { runStatusLine(run, empty, COLUMNS) })
    }
}
