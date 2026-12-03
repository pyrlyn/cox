package cox.sandbox

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import platform.posix.SIGKILL
import platform.posix.kill
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * How a run ends early: every way must leave no process of its group behind. These run in real time (`runBlocking`):
 * the timeouts and graces are what is under test. The commands run bare, so a pid they write is a pid out here.
 */
class PosixCommandStopTest {
    private val scratch = ScratchDir()
    private val pidFile = "${scratch.base}/pid"

    @AfterTest
    fun removeScratch() {
        scratch.close()
    }

    @Test
    fun timeoutKillsTheProcessGroup() =
        runBlocking {
            val start = TimeSource.Monotonic.markNow()
            val run = runCollecting(shell(scratch.base, "sleep 30 & echo $! > pid; echo started; wait"), 1.seconds)
            assertTrue(start.elapsedNow() < 8.seconds, "${start.elapsedNow()}")
            assertEquals(Stop.TIMED_OUT, run.stopped)
            assertEquals("started\n", run.text())
            assertTrue(goneSoon(pidIn(pidFile)), "the backgrounded sleep survived the timeout")
        }

    @Test
    fun aCommandIgnoringTermIsKilledAfterTheGrace() =
        runBlocking {
            val start = TimeSource.Monotonic.markNow()
            val line = "trap '' TERM; echo $$ > pid; echo ready; while :; do sleep 1; done"
            val run = runCollecting(shell(scratch.base, line), 1.seconds)
            val elapsed = start.elapsedNow()
            assertTrue(elapsed >= 2.5.seconds && elapsed < 8.seconds, "$elapsed")
            assertEquals(Stop.TIMED_OUT, run.stopped)
            assertEquals(128 + 9, run.code)
            assertTrue(goneSoon(-pidIn(pidFile)), "the group outlived SIGKILL")
        }

    @Test
    fun cancelStopsTheCommandAndPropagates() =
        runBlocking {
            val chunks = mutableListOf<ByteArray>()
            var outcome: Throwable? = null
            val start = TimeSource.Monotonic.markNow()
            val job =
                launch {
                    outcome =
                        runCatching {
                            runCollecting(shell(scratch.base, "echo $$ > pid; echo go; sleep 30"), 60.seconds, chunks)
                        }.exceptionOrNull()
                }
            delay(300.milliseconds)
            job.cancelAndJoin()
            assertTrue(start.elapsedNow() < 8.seconds, "${start.elapsedNow()}")
            assertIs<CancellationException>(outcome)
            assertEquals("go\r\n", chunks.joinToString("") { it.decodeToString() })
            assertTrue(goneSoon(-pidIn(pidFile)), "the group outlived the cancel")
        }

    @Test
    fun droppedRunLeavesNothingRunning() =
        runBlocking {
            val start = TimeSource.Monotonic.markNow()
            val run =
                withTimeoutOrNull(300.milliseconds) { runCollecting(shell(scratch.base, "echo $$ > pid; sleep 30")) }
            assertNull(run)
            assertTrue(start.elapsedNow() < 10.seconds, "${start.elapsedNow()}")
            assertTrue(goneSoon(-pidIn(pidFile)), "the reader or the command outlived its dropped run")
        }

    @Test
    fun aThrowingOutputCallbackKillsTheGroupAtOnce() =
        runBlocking {
            val start = TimeSource.Monotonic.markNow()
            assertFailsWith<IllegalStateException> {
                PosixCommandRunner.run(shell(scratch.base, "echo $$ > pid; echo go; sleep 30"), 60.seconds) {
                    error("sink closed")
                }
            }
            assertTrue(start.elapsedNow() < 2.seconds, "${start.elapsedNow()}")
            assertTrue(goneSoon(-pidIn(pidFile)), "the group outlived the failed run")
        }

    @Test
    fun aShellThatExitedDoesNotWaitForAJobStillWriting() =
        runBlocking {
            // The job ignores the hangup its session leader's exit sends, and writes more often than the reader's
            // poll slice. On Linux the terminal so never goes quiet and the reap grace ends the run with SIGKILL to
            // the group. macOS revokes the terminal when the session leader exits, so the job's writes fail, the
            // reader finds it quiet, and the run ends as a plain exit that signals nobody, as the archive's did.
            val line = "(trap '' HUP; while :; do echo x; sleep 0.01; done) & echo $! > pid"
            val start = TimeSource.Monotonic.markNow()
            val run = runCollecting(shell(scratch.base, line), 60.seconds)
            val elapsed = start.elapsedNow()
            val job = pidIn(pidFile)
            val gone = goneSoon(job)
            // A job that slipped past the runner ignores hangups, so the test must not leave it running.
            if (!gone) kill(job, SIGKILL)
            if (PosixHostProbe.os == HostOs.LINUX) assertTrue(gone, "the writing job outlived the reap grace")
            assertTrue(elapsed < 5.seconds, "$elapsed")
            assertEquals(0, run.code)
            assertNull(run.stopped)
        }

    @Test
    fun leaderStaysUnreapedAfterItsExitIsSeen() {
        val child = spawnDetached("/bin/sh", listOf("sh", "-c", "exit 3"))
        assertTrue(waitUnreaped(child.pid))
        assertEquals(3, reap(child.pid))
    }
}
