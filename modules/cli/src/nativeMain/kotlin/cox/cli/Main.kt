package cox.cli

import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.fputs
import platform.posix.stderr
import kotlin.system.exitProcess

@OptIn(ExperimentalForeignApi::class)
private object StdConsole : Console {
    override fun out(line: String) {
        println(line)
    }

    override fun err(line: String) {
        fputs(line + "\n", stderr)
    }
}

public fun main(arguments: Array<String>) {
    exitProcess(runCli(arguments.toList(), StdConsole))
}
