package cox.sandbox.testkit

import cox.protocol.ToolError
import cox.protocol.ToolException
import cox.sandbox.ChildCommand
import cox.sandbox.LandlockPlan
import cox.sandbox.SandboxedCommand
import cox.sandbox.Stop
import cox.sandbox.child
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class FakeCommandRunnerTest {
    private val command = ChildCommand(listOf("/bin/sh", "-c", "echo"), "/w", mapOf("PATH" to "/usr/bin"))

    @Test
    fun deliversChunksInOrderAndReturnsThemWithTheExitCode() =
        runTest {
            val runner =
                FakeCommandRunner {
                    FakeRun(
                        listOf(FakeChunk("one\r\n"), FakeChunk("two\r\n", 300.milliseconds)),
                        FakeEnd.Exit(3, 100.milliseconds),
                    )
                }
            val seen = mutableListOf<String>()
            val run = runner.run(command, 10.seconds) { seen += it.decodeToString() }
            assertEquals(listOf("one\r\n", "two\r\n"), seen)
            assertEquals("one\r\ntwo\r\n", run.raw.decodeToString())
            assertEquals(3, run.code)
            assertNull(run.stopped)
            assertEquals(400.milliseconds, run.elapsed)
        }

    @Test
    fun aHangingCommandTimesOutWithTheOutputItHad() =
        runTest {
            val runner = FakeCommandRunner { FakeRun(listOf(FakeChunk("started\r\n")), FakeEnd.Hang) }
            val seen = mutableListOf<String>()
            val run = runner.run(command, 1.seconds) { seen += it.decodeToString() }
            assertEquals(listOf("started\r\n"), seen)
            assertEquals("started\r\n", run.raw.decodeToString())
            assertEquals(Stop.TIMED_OUT, run.stopped)
            assertEquals(TERMINATED_CODE, run.code)
            assertEquals(1.seconds, run.elapsed)
        }

    @Test
    fun outputDueAfterTheTimeoutIsNeverDelivered() =
        runTest {
            val runner =
                FakeCommandRunner {
                    FakeRun(listOf(FakeChunk("early"), FakeChunk("late", 5.seconds)), FakeEnd.Exit(0))
                }
            val seen = mutableListOf<String>()
            val run = runner.run(command, 2.seconds) { seen += it.decodeToString() }
            assertEquals(listOf("early"), seen)
            assertEquals("early", run.raw.decodeToString())
            assertEquals(Stop.TIMED_OUT, run.stopped)
        }

    @Test
    fun cancellingTheCallerEndsTheRunWithoutAResult() =
        runTest {
            val runner = FakeCommandRunner { FakeRun(listOf(FakeChunk("go")), FakeEnd.Hang) }
            var outcome: Throwable? = null
            val job =
                launch {
                    outcome = runCatching { runner.run(command, 60.seconds) {} }.exceptionOrNull()
                }
            delay(300.milliseconds)
            job.cancelAndJoin()
            assertTrue(outcome is CancellationException, "$outcome")
            assertEquals(1, runner.cancelled)
        }

    @Test
    fun aCommandThatCannotStartFailsWithItsErrorAndIsStillRecorded() =
        runTest {
            val runner = FakeCommandRunner { FakeRun(end = FakeEnd.Fail()) }
            val failure = assertFailsWith<ToolException> { runner.run(command, 1.seconds) {} }
            assertEquals(ToolError.Io, failure.error)
            assertEquals(listOf(command), runner.commands)
        }

    @Test
    fun aThrowingOutputCallbackEndsTheRunWithItsException() =
        runTest {
            val runner = FakeCommandRunner { FakeRun(listOf(FakeChunk("x")), FakeEnd.Hang) }
            assertFailsWith<IllegalStateException> { runner.run(command, 60.seconds) { error("sink closed") } }
            assertEquals(0, runner.cancelled)
        }

    @Test
    fun recordsEachCommandWithItsLandlockPlan() =
        runTest {
            val runner = FakeCommandRunner { FakeRun() }
            val plan = LandlockPlan(network = false, writable = listOf("/w"))
            val confined = SandboxedCommand(listOf("/bin/sh", "-c", "ls"), plan).child("/w", emptyMap())
            val run = runner.run(confined, 1.seconds) {}
            assertEquals(0, run.code)
            assertEquals(listOf(confined), runner.commands)
            assertEquals(plan, runner.commands.single().landlock)
        }
}
