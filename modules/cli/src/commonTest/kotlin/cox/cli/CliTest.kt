package cox.cli

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** Records what a command prints, for the assertions. */
internal class RecordingConsole : Console {
    val out = mutableListOf<String>()
    val err = mutableListOf<String>()

    override fun out(line: String) {
        out += line
    }

    override fun err(line: String) {
        err += line
    }
}

class CliTest {
    private fun run(vararg arguments: String): Pair<Int, RecordingConsole> {
        val console = RecordingConsole()
        // The flags never open the store, so asking for its folder is a failure of the test.
        val exit = runBlockingTest { runCli(arguments.toList(), console) { error("the store was opened") } }
        return exit to console
    }

    @Test
    fun versionFlagsPrintTheBuildVersion() {
        for (flag in listOf("--version", "-V")) {
            val (exit, console) = run(flag)
            assertEquals(EXIT_OK, exit)
            assertEquals(listOf("cox $COX_VERSION"), console.out)
            assertEquals(emptyList(), console.err)
        }
    }

    @Test
    fun helpFlagsAndABareCommandPrintTheUsage() {
        for (arguments in listOf(listOf("--help"), listOf("-h"), emptyList())) {
            val (exit, console) = run(*arguments.toTypedArray())
            assertEquals(EXIT_OK, exit)
            assertEquals(listOf(USAGE), console.out)
            assertEquals(emptyList(), console.err)
        }
    }

    @Test
    fun anUnknownArgumentIsAUsageError() {
        val (exit, console) = run("--frobnicate")
        assertEquals(EXIT_USAGE, exit)
        assertEquals(emptyList(), console.out)
        assertEquals(listOf("cox: unexpected argument '--frobnicate'", "Try 'cox --help'."), console.err)
    }

    @Test
    fun anArgumentAfterAFlagIsAUsageError() {
        val (exit, console) = run("--version", "extra")
        assertEquals(EXIT_USAGE, exit)
        assertEquals(emptyList(), console.out)
        assertEquals("cox: unexpected argument 'extra'", console.err.first())
    }
}

/** [block]'s result, run under the test dispatcher. */
internal fun <T> runBlockingTest(block: suspend () -> T): T {
    var result: Result<T>? = null
    runTest { result = runCatching { block() } }
    return checkNotNull(result).getOrThrow()
}
