package cox.cli

import cox.target.LaunchCommand
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals

private const val REMOTE_CODE = 3

/** The real launcher runner against local programs: no target, only the pipes and the exit code. */
class ProcessRunnerTest {
    private fun run(
        command: LaunchCommand,
        lines: List<String>,
    ): Pair<Int, RecordingConsole> {
        val console = RecordingConsole()
        val input = ArrayDeque(lines)
        val code =
            runBlockingTest {
                withContext(Dispatchers.Default) { ProcessRunner.run(command, { input.removeFirstOrNull() }, console) }
            }
        return code to console
    }

    @Test
    fun theInputReachesTheChildAndItsLinesComeBack() {
        val (code, console) = run(LaunchCommand("/bin/cat", emptyList(), emptyMap()), listOf("\"first\"", "second"))
        assertEquals(EXIT_OK, code)
        assertEquals(listOf("\"first\"", "second"), console.out)
    }

    @Test
    fun theChildsExitCodeAndStderrComeBackWithNothingOfThisEnvironment() {
        val script = "echo \"[\$HOME]\" >&2; exit $REMOTE_CODE"
        val (code, console) = run(LaunchCommand("/bin/sh", listOf("-c", script), emptyMap()), emptyList())
        assertEquals(REMOTE_CODE, code)
        assertEquals(listOf("[]"), console.err)
    }
}
