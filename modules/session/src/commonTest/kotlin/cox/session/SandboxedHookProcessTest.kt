package cox.session

import cox.ext.ExtException
import cox.protocol.SandboxMode
import cox.protocol.SandboxPolicy
import cox.sandbox.Sandbox
import cox.sandbox.testkit.FakeHost
import cox.sandbox.testkit.FakeTree
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** A hook command's confinement and environment, over a runner that records instead of running. */
class SandboxedHookProcessTest {
    private class Recorder(
        private val answer: PipedRun? = PipedRun(0, "{}".encodeToByteArray(), "warn".encodeToByteArray(), false),
    ) : PipedRunner {
        val seen = ArrayList<PipedCommand>()

        override suspend fun run(command: PipedCommand): PipedRun? {
            seen += command
            return answer
        }
    }

    private val environment = mapOf("PATH" to "/bin", "HOME" to "/home/u", "ANTHROPIC_API_KEY" to "k-test")

    private fun process(
        host: FakeHost?,
        mode: SandboxMode,
        runner: PipedRunner,
    ) = SandboxedHookProcess(
        host?.let { Sandbox(it, FakeTree()) },
        SandboxPolicy(mode),
        listOf(WORK),
        WORK,
        environment,
        runner,
    )

    @Test
    fun aHookRunsWrappedWithOnlyTheChildEnvironmentAndItsPayloadOnStdin() =
        runTest {
            val runner = Recorder()
            val run = process(FakeHost.MAC, SandboxMode.WORKSPACE_WRITE, runner).run("echo hi", "{\"a\":1}", 5.seconds)

            assertEquals(0, run.code)
            assertEquals("{}", run.stdout)
            assertEquals("warn", run.stderr)
            val command = runner.seen.single()
            assertEquals("sandbox-exec", command.argv.first().substringAfterLast('/'))
            assertEquals(listOf("/bin/sh", "-c", "echo hi"), command.argv.takeLast(3))
            assertEquals(mapOf("PATH" to "/bin", "HOME" to "/home/u"), command.env)
            assertEquals("{\"a\":1}", command.stdin.decodeToString())
            assertEquals(WORK, command.cwd)
            assertEquals(5.seconds, command.timeout)
        }

    @Test
    fun withTheSandboxOffTheHookRunsBare() =
        runTest {
            val runner = Recorder()
            process(null, SandboxMode.DANGER_FULL_ACCESS, runner).run("true", "", 1.seconds)

            assertEquals(listOf("/bin/sh", "-c", "true"), runner.seen.single().argv)
        }

    @Test
    fun aHostThatCannotWrapTheHookNeverRunsItBare() =
        runTest {
            for (host in listOf(null, FakeHost.LINUX_LANDLOCK, FakeHost.LINUX_BARE)) {
                val runner = Recorder()
                val refused =
                    assertFailsWith<ExtException> {
                        process(host, SandboxMode.WORKSPACE_WRITE, runner).run("true", "", 1.seconds)
                    }
                assertEquals(SandboxedHookProcess.UNWRAPPABLE, refused.message)
                assertTrue(runner.seen.isEmpty(), "$host")
            }
        }

    @Test
    fun aHookThatTimesOutOrCannotStartFails() =
        runTest {
            val late = Recorder(PipedRun(null, ByteArray(0), ByteArray(0), timedOut = true))
            val timedOut =
                assertFailsWith<ExtException> {
                    process(null, SandboxMode.DANGER_FULL_ACCESS, late).run("sleep 9", "", 1.seconds)
                }
            assertEquals("timed out after 1s", timedOut.message)

            val missing = Recorder(null)
            val notStarted =
                assertFailsWith<ExtException> {
                    process(null, SandboxMode.DANGER_FULL_ACCESS, missing).run("x", "", 1.seconds)
                }
            assertEquals("could not start `/bin/sh`", notStarted.message)
        }

    private companion object {
        const val WORK = "/work"
    }
}
