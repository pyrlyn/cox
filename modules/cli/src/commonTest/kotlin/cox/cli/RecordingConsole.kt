package cox.cli

import kotlinx.coroutines.test.runTest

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

/** [block]'s result, run under the test dispatcher. */
internal fun <T> runBlockingTest(block: suspend () -> T): T {
    var result: Result<T>? = null
    runTest { result = runCatching { block() } }
    return checkNotNull(result).getOrThrow()
}
