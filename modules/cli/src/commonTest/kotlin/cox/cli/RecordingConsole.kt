package cox.cli

import kotlinx.coroutines.test.runTest

/** Records what a command prints, for the assertions; [raw] is the result stream byte for byte, line ends included. */
internal open class RecordingConsole : Console {
    val out = mutableListOf<String>()
    val err = mutableListOf<String>()
    val raw = StringBuilder()

    override fun out(line: String) {
        out += line
        write(line + "\n")
    }

    override fun err(line: String) {
        err += line
    }

    override fun write(text: String) {
        raw.append(text)
    }
}

/** [block]'s result, run under the test dispatcher. */
internal fun <T> runBlockingTest(block: suspend () -> T): T {
    var result: Result<T>? = null
    runTest { result = runCatching { block() } }
    return checkNotNull(result).getOrThrow()
}
