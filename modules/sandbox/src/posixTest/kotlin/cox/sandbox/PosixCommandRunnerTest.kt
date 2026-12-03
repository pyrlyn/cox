package cox.sandbox

import cox.protocol.SandboxMode
import cox.protocol.ToolError
import cox.protocol.ToolException
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val FD_PROBE_LIMIT = 255

/** The runner against a real `/bin/sh`: what reaches the child, and what comes back. */
class PosixCommandRunnerTest {
    private val scratch = ScratchDir()

    @AfterTest
    fun removeScratch() {
        scratch.close()
    }

    @Test
    fun streamsInPiecesAndKeepsTheRawOutput() =
        runTest {
            val chunks = mutableListOf<ByteArray>()
            val run = runCollecting(shell(scratch.base, "printf 'one\\n'; sleep 0.3; printf 'two\\n'"), chunks = chunks)
            assertTrue(chunks.size >= 2, "streamed in pieces: ${chunks.map { it.decodeToString() }}")
            assertEquals("one\r\ntwo\r\n", chunks.joinToString("") { it.decodeToString() })
            assertEquals("one\r\ntwo\r\n", run.raw.decodeToString())
            assertEquals(0, run.code)
            assertNull(run.stopped)
        }

    @Test
    fun reportsTheExitCodeOrTheSignalThatEndedTheCommand() =
        runTest {
            assertEquals(3, runCollecting(shell(scratch.base, "exit 3")).code)
            assertEquals(128 + 9, runCollecting(shell(scratch.base, "kill -9 $$")).code)
        }

    @Test
    fun passesExactlyTheGivenEnvironmentAndDirectory() =
        runTest {
            val command =
                ChildCommand(
                    listOf("/bin/sh", "-c", "pwd; env"),
                    scratch.base,
                    SHELL_ENV + ("COX_FAKE" to "x"),
                )
            val lines = runCollecting(command).text().lines()
            assertEquals(scratch.base, lines.first())
            assertTrue("COX_FAKE=x" in lines, "$lines")
            assertTrue("PATH=/usr/bin:/bin" in lines, "$lines")
            // The test process has a HOME; the child must not, since nobody passed it.
            assertFalse(lines.any { it.startsWith("HOME=") }, "$lines")
        }

    @Test
    fun theCommandHasAFortyByOneTwentyTerminalAsItsControllingTerminal() =
        runTest {
            val run = runCollecting(shell(scratch.base, "test -t 0 && test -t 1 && test -t 2 && stty size < /dev/tty"))
            assertEquals("40 120\n", run.text())
            assertEquals(0, run.code)
        }

    @Test
    fun noDescriptorOfThisProcessReachesTheCommand() =
        runTest {
            // A descriptor this process holds open without close-on-exec, which only the child's sweep can stop.
            val held = platform.posix.dup(0)
            try {
                assertTrue(held in 3..FD_PROBE_LIMIT, "$held")
                // `test` stats each descriptor without opening one: `ls /dev/fd` would count its own, and a redirection
                // makes the shell park its stdout on a spare descriptor first.
                val probe = "for f in $(seq 3 $FD_PROBE_LIMIT); do test -e /dev/fd/\$f && echo \$f; done; echo end"
                assertEquals("end\n", runCollecting(shell(scratch.base, probe)).text())
            } finally {
                closeDescriptor(held)
            }
        }

    @Test
    fun aProgramWithoutASlashIsFoundOnTheChildsPath() =
        runTest {
            val found = runCollecting(ChildCommand(listOf("sh", "-c", "echo found"), scratch.base, SHELL_ENV))
            assertEquals("found\n", found.text())
            // With no PATH at all the child's lookup falls back to the system directories.
            val fallback = runCollecting(ChildCommand(listOf("sh", "-c", "echo fallback"), scratch.base, emptyMap()))
            assertEquals("fallback\n", fallback.text())
        }

    @Test
    fun aCommandThatCannotStartIsAnIoError() =
        runTest {
            val missing = ChildCommand(listOf("${scratch.base}/missing"), scratch.base, SHELL_ENV)
            assertEquals(ToolError.Io, assertFailsWith<ToolException> { runCollecting(missing) }.error)
            val notOnPath = ChildCommand(listOf("cox-no-such-program"), scratch.base, SHELL_ENV)
            assertEquals(ToolError.Io, assertFailsWith<ToolException> { runCollecting(notOnPath) }.error)
            val nowhere = shell("${scratch.base}/gone", "echo never")
            assertEquals(ToolError.Io, assertFailsWith<ToolException> { runCollecting(nowhere) }.error)
            writeText("${scratch.base}/plain", "echo never\n")
            val notExecutable = ChildCommand(listOf("${scratch.base}/plain"), scratch.base, SHELL_ENV)
            assertEquals(ToolError.Io, assertFailsWith<ToolException> { runCollecting(notExecutable) }.error)
        }

    @Test
    fun runsUnderEverySandboxMode() =
        runTest {
            for (mode in SandboxMode.entries) {
                val run = sandboxed(scratch.base, mode, network = false, "echo ok")
                assertEquals("ok\n", run.text(), "$mode")
                assertEquals(0, run.code, "$mode")
            }
        }
}
