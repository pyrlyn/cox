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

/**
 * The status line runner: the archive's `newer_input_cancels_the_running_command` and
 * `status_line_starts_only_with_a_command`, the debounce and refresh under virtual time.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StatusLineLoopTest {
    private val empty = JsonObject(emptyMap())

    private val workspaceWrite = SandboxPolicy(SandboxMode.WORKSPACE_WRITE, network = true, writable = listOf("/w"))

    @Test
    fun theRowTurnsOnOnlyWithACommandTheHostCanWrap() =
        runBlocking {
            val scope = CoroutineScope(Job())
            val answers = Channel<Msg>(Channel.UNLIMITED)

            fun host(
                sandbox: Sandbox?,
                mode: SandboxMode,
            ) = StatusLineHost(
                sandbox,
                workspaceWrite.copy(mode = mode),
                listOf("/"),
                emptyMap(),
                SessionId.new(),
                ROOT,
            )

            val off = State(PermissionMode.DEFAULT, SandboxMode.WORKSPACE_WRITE, TERMINAL_COLUMNS)
            val none = host(null, SandboxMode.WORKSPACE_WRITE)
            assertNull(off.startStatusLine(StatusLineSettings(""), none, scope, answers))
            assertNull(off.statusScript)

            val refused = State(PermissionMode.DEFAULT, SandboxMode.WORKSPACE_WRITE, TERMINAL_COLUMNS)
            assertNull(refused.startStatusLine(StatusLineSettings("echo hi"), none, scope, answers))
            assertNull(refused.statusScript)
            val warning = assertIs<Cell.Notice>(refused.transcript.last())
            assertEquals(Level.WARN, warning.level)
            assertTrue(warning.text.startsWith("tui.status_line is off: no sandbox backend"), warning.text)

            val on = State(PermissionMode.DEFAULT, SandboxMode.DANGER_FULL_ACCESS, TERMINAL_COLUMNS)
            val full = host(null, SandboxMode.DANGER_FULL_ACCESS)
            val asks = on.startStatusLine(StatusLineSettings("echo hi"), full, scope, answers)
            assertEquals(true, on.statusScript?.enabled)
            asks!!.send(Ask.StatusLine(empty, COLUMNS))
            assertEquals(Msg.StatusLine("hi"), withTimeout(5.seconds) { answers.receive() })
            scope.cancel()
        }

    @Test
    fun theRunnerDebouncesAndANewerInputDropsTheOneInFlight() =
        runTest {
            val asks = Channel<String>(Channel.UNLIMITED)
            val ran = mutableListOf<String>()
            val lines = mutableListOf<String?>()
            val loop =
                launch {
                    statusLineLoop(asks, null, { ask ->
                        ran += ask
                        delay(if (ask == "slow") 5000 else 10)
                        ask
                    }) {
                        lines += it
                    }
                }
            asks.send("a")
            advanceTimeBy(100)
            asks.send("slow")
            advanceTimeBy(STATUS_LINE_DEBOUNCE + 100.milliseconds)
            assertEquals(listOf("slow"), ran, "only the last input within the debounce runs")
            asks.send("fast")
            advanceTimeBy(STATUS_LINE_DEBOUNCE + 100.milliseconds)
            advanceTimeBy(10_000)
            assertEquals(listOf<String?>("fast"), lines, "the slow run was dropped")
            loop.cancel()
        }

    @Test
    fun refreshRunsTheLastInputAgain() =
        runTest {
            val asks = Channel<String>(Channel.UNLIMITED)
            val lines = mutableListOf<String?>()
            val loop = launch { statusLineLoop(asks, 5.seconds, { it }) { lines += it } }
            runCurrent()
            advanceTimeBy(6_000)
            assertEquals(emptyList(), lines, "nothing to refresh before the first input")
            asks.send("x")
            advanceTimeBy(1_000)
            assertEquals(listOf<String?>("x"), lines)
            advanceTimeBy(10_000)
            assertEquals(listOf<String?>("x", "x", "x"), lines)
            loop.cancel()
        }

    @Test
    fun aNewerInputKillsTheRunningCommand() =
        runBlocking {
            val asks = Channel<String>(Channel.UNLIMITED)
            val lines = Channel<String?>(Channel.UNLIMITED)
            val command = "if grep -q slow; then sleep 5; echo slow; else echo fast; fi"
            val run = StatusLineRun(listOf("/bin/sh", "-c", command), "/", mapOf("PATH" to "/usr/bin:/bin"), 10.seconds)
            val loop =
                launch(Dispatchers.Default.limitedParallelism(1)) {
                    statusLineLoop(
                        asks,
                        null,
                        { ask -> runStatusLine(run, buildJsonObject { put("k", ask) }, COLUMNS) },
                    ) {
                        lines.send(it)
                    }
                }
            asks.send("slow")
            // Past the debounce, so the slow run is in flight.
            delay(600)
            asks.send("fast")
            assertEquals("fast", withTimeout(3.seconds) { lines.receive() })
            loop.cancel()
        }
}
