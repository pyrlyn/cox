package cox.cli

import kotlinx.coroutines.runBlocking
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.writeString

/** One `cox` line run in a scratch home: the exit code and what it printed. */
internal class Ran(
    val exit: Int,
    val out: List<String>,
    val err: List<String>,
)

/** A scratch home with a working folder in it, so a line never reads the developer's own `~/.cox`. */
internal class Scratch(
    root: Path,
) {
    val home: Path = Path(root, "home")
    val cwd: Path = Path(root, "work")

    init {
        SystemFileSystem.createDirectories(home)
        SystemFileSystem.createDirectories(cwd)
    }

    fun cox(
        vararg arguments: String,
        environment: Map<String, String> = emptyMap(),
    ): Ran = cox(arguments.toList(), environment)

    /**
     * [stdin] is what standard input gives, one line each, then its end; [devices] what lies beyond the streams. With
     * [realTime], deadlines run on the wall clock: a plugin answers on its own worker thread, which virtual time would
     * overtake at once.
     */
    fun cox(
        arguments: List<String>,
        environment: Map<String, String> = emptyMap(),
        stdin: List<String> = emptyList(),
        devices: Devices = Devices(),
        realTime: Boolean = false,
    ): Ran {
        val console = RecordingConsole()
        val env = mapOf("COX_HOME" to home.toString(), "HOME" to home.toString()) + environment
        val lines = ArrayDeque(stdin)
        val host = Host(console, env, cwd, stdin = { lines.removeFirstOrNull() }, devices = devices)
        val exit =
            if (realTime) {
                runBlocking {
                    runCli(
                        arguments,
                        host,
                    )
                }
            } else {
                runBlockingTest { runCli(arguments, host) }
            }
        return Ran(exit, console.out, console.err)
    }

    fun write(
        path: Path,
        text: String,
    ) {
        path.parent?.let { SystemFileSystem.createDirectories(it) }
        SystemFileSystem.sink(path).buffered().use { it.writeString(text) }
    }
}
