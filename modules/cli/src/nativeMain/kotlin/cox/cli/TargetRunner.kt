package cox.cli

import cox.target.LaunchCommand
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.io.Buffer
import kotlinx.io.indexOf
import kotlinx.io.readLine
import process.ChildOutput
import process.Command
import process.ExitStatus
import process.PipedChild
import process.ProcessException
import process.envVars
import process.spawnPipes
import process.status
import kotlin.time.Duration.Companion.seconds

/**
 * Starts a target's launcher and returns its exit code. With [input] `null` the launcher shares this terminal;
 * otherwise its stdin is fed [input]'s lines and its output lines are printed to [console].
 */
internal fun interface TargetRunner {
    suspend fun run(
        command: LaunchCommand,
        input: (suspend () -> String?)?,
        console: Console,
    ): Int
}

/** A process that starts no launcher: the default, so a test reaches no host it did not stand in for. */
internal val NO_TARGETS = TargetRunner { command, _, _ -> throw Refused("this process starts no ${command.program}") }

// How long a child that closed its output may take to report its exit, and how much output one read takes.
private const val EXIT_WAIT_S = 5
private const val CHUNK = 8 * 1024

/** The launcher as a child of this process, with exactly the environment `:target` kept for it. */
internal object ProcessRunner : TargetRunner {
    override suspend fun run(
        command: LaunchCommand,
        input: (suspend () -> String?)?,
        console: Console,
    ): Int {
        val spawn = Command(command.program, command.args)
        // A key in this process must not follow the session to the target.
        envVars().map { it.first }.filter { it !in command.env }.forEach { spawn.envRemove(it) }
        command.env.forEach { (key, value) -> spawn.env(key, value) }
        return try {
            if (input == null) withContext(Dispatchers.IO) { code(spawn.status()) } else piped(spawn, input, console)
        } catch (e: ProcessException) {
            throw Refused("cannot start ${command.program}: ${e.message}", e)
        }
    }

    private suspend fun piped(
        spawn: Command,
        input: suspend () -> String?,
        console: Console,
    ): Int {
        val child = withContext(Dispatchers.IO) { spawn.spawnPipes() }
        return child.use {
            coroutineScope {
                val feeding = launch(Dispatchers.IO) { feed(child, input) }
                listOf(relay(child.stdout, console::out), relay(child.stderr, console::err)).joinAll()
                // Our stdin is the remote approvals channel and a terminal's never ends: stop reading it.
                feeding.cancelAndJoin()
                withContext(Dispatchers.IO) { child.waitFor(EXIT_WAIT_S.seconds) }?.let(::code) ?: EXIT_FAILURE
            }
        }
    }

    private suspend fun feed(
        child: PipedChild,
        input: suspend () -> String?,
    ) {
        try {
            while (true) child.stdin.write(((input() ?: break) + "\n").encodeToByteArray())
            child.stdin.close()
        } catch (_: ProcessException) {
            // The remote stopped reading; what it already has is what it gets.
        }
    }

    private fun CoroutineScope.relay(
        output: ChildOutput,
        print: (String) -> Unit,
    ) = launch(Dispatchers.IO) {
        val chunk = ByteArray(CHUNK)
        val pending = Buffer()
        while (true) {
            val read = output.read(chunk)
            if (read < 0) break
            pending.write(chunk, 0, read)
            while (pending.indexOf('\n'.code.toByte()) >= 0) pending.readLine()?.let(print)
        }
        pending.readLine()?.let(print)
    }

    /** A launcher killed by a signal has no code, which is a failure to a script. */
    private fun code(status: ExitStatus): Int = (status as? ExitStatus.Exited)?.code ?: EXIT_FAILURE
}
