package cox.cli

import cli.terminalSettings
import cli.write
import cox.mcp.BrowserOpener
import cox.mcp.platformKeyring
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.IO
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.produce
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

    // Kotlin's print writes straight to the descriptor, so a prompt shows before the line that answers it is read.
    override fun write(text: String) {
        print(text)
    }
}

// A blocked read cannot be cancelled, so stdin is read on a thread of its own that nothing waits for: the process
// exits with it still blocked.
@OptIn(ExperimentalCoroutinesApi::class, DelicateCoroutinesApi::class)
private val stdinLines: ReceiveChannel<String> by lazy {
    GlobalScope.produce(Dispatchers.IO) {
        while (true) send(readlnOrNull() ?: break)
    }
}

public fun main(arguments: Array<String>) {
    val environment = envVars().toMap()
    val host =
        Host(
            console = StdConsole,
            environment = environment,
            cwd = SystemFileSystem.resolve(Path(".")),
            stdin = { stdinLines.receiveCatching().getOrNull() },
            terminal = Terminal(terminalSettings(BIN)) { it.write() },
            devices =
                Devices(
                    platformKeyring(environment),
                    opener = BrowserOpener(environment::get),
                    targets = ProcessRunner,
                    terminal = TerminalDevices(systemTty(), SystemKeyboard),
                ),
        )
    exitProcess(runBlocking { runCli(arguments.toList(), host) })
}
