package cox.cli

import cli.terminalSettings
import cli.write
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.runBlocking
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import platform.posix.fputs
import platform.posix.stderr
import process.envVars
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
    val host =
        Host(
            console = StdConsole,
            environment = envVars().toMap(),
            cwd = SystemFileSystem.resolve(Path(".")),
            settings = terminalSettings(BIN),
            printExit = { it.write() },
        )
    exitProcess(runBlocking { runCli(arguments.toList(), host) })
}
