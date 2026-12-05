package cox.session

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import process.ChildOutput
import process.Command
import process.ExitStatus
import process.PipedChild
import process.ProcessException
import process.envVars
import process.spawnPipes
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/** [PipedRunner] over the kit's process API. */
public object KitPipedRunner : PipedRunner {
    private const val CHUNK = 1024

    override suspend fun run(command: PipedCommand): PipedRun? {
        val spawn = Command(command.argv.first(), command.argv.drop(1)).currentDir(command.cwd)
        // A key of this process must not follow the command: API keys above all.
        envVars().map { it.first }.filter { it !in command.env }.forEach { spawn.envRemove(it) }
        command.env.forEach { (key, value) -> spawn.env(key, value) }
        val child =
            try {
                withContext(Dispatchers.IO) { spawn.spawnPipes() }
            } catch (_: ProcessException) {
                return null
            }
        return child.use { talk(it, command) }
    }

    @OptIn(ExperimentalAtomicApi::class)
    private suspend fun talk(
        child: PipedChild,
        command: PipedCommand,
    ): PipedRun =
        coroutineScope {
            val started = TimeSource.Monotonic.markNow()
            val expired = AtomicBoolean(false)
            // Ends the child at the deadline, or as soon as this run is cancelled; a killed child never succeeds. The
            // deadline is wall-clock time whatever dispatcher the caller runs on: a test's virtual clock never waits.
            val deadline =
                launch(Dispatchers.Default) {
                    try {
                        delay(command.timeout)
                        expired.store(true)
                    } finally {
                        child.kill()
                    }
                }
            launch(Dispatchers.IO) {
                try {
                    child.stdin.write(command.stdin)
                    child.stdin.close()
                } catch (_: ProcessException) {
                    // A command that never reads its stdin closes the pipe: not an error.
                }
            }
            val stderr = async(Dispatchers.IO) { drain(child.stderr, command.caps.stderr) }
            val stdout = async(Dispatchers.IO) { drain(child.stdout, command.caps.stdout) }.await()
            val left = (command.timeout - started.elapsedNow()).coerceAtLeast(1.milliseconds)
            val status = withContext(Dispatchers.IO) { runCatching { child.waitFor(left) }.getOrNull() }
            deadline.cancel()
            val code = (status as? ExitStatus.Exited)?.code
            PipedRun(code, stdout, stderr.await(), expired.load() || status == null)
        }

    /** Everything [output] writes until it ends, keeping the first [cap] bytes; reading on keeps the child going. */
    private fun drain(
        output: ChildOutput,
        cap: Int,
    ): ByteArray {
        val kept = ByteArray(cap)
        var size = 0
        val chunk = ByteArray(CHUNK)
        while (true) {
            val read = output.read(chunk)
            if (read < 0) break
            val take = minOf(read, cap - size)
            chunk.copyInto(kept, size, 0, take)
            size += take
        }
        return kept.copyOf(size)
    }
}
