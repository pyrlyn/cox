package cox.jsonrpc

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import process.Command
import process.PipedChild
import process.ProcessException
import process.envVars
import process.spawnPipes
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * Starts [command] with piped stdin, stdout and stderr, in a process group of its own so that closing its pipe stops
 * it and everything it started. The child gets exactly [env]: nothing of this process's own environment, API keys
 * above all, leaks past the caller's allowlist. It runs in [cwd], or in this process's directory when that is `null`.
 * Throws [ProcessException] when it cannot be started.
 */
public fun pipedChild(
    command: String,
    args: List<String>,
    env: Map<String, String>,
    cwd: String? = null,
): PipedChild {
    val spawn = Command(command, args)
    cwd?.let { spawn.currentDir(it) }
    envVars().map { it.first }.filter { it !in env }.forEach { spawn.envRemove(it) }
    env.forEach { (key, value) -> spawn.env(key, value) }
    return spawn.spawnPipes()
}

/**
 * A child's stdin and stdout as a [Pipe]. Its stderr is read to the end, since a pipe nobody reads fills and stops the
 * child, and only the last [keepStderr] bytes of it are kept, for [stderrTail]; none by default.
 */
@OptIn(ExperimentalAtomicApi::class)
public class ChildPipe(
    private val child: PipedChild,
    private val keepStderr: Int = 0,
) : Pipe {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tail = AtomicReference(ByteArray(0))

    init {
        scope.launch {
            val chunk = ByteArray(STDERR_CHUNK)
            while (true) {
                // A child's log lines would corrupt the terminal cox draws on, so they are never echoed.
                val read = child.stderr.read(chunk)
                if (read < 0) break
                if (keepStderr > 0) {
                    val kept = tail.load() + chunk.copyOf(read)
                    tail.store(kept.copyOfRange((kept.size - keepStderr).coerceAtLeast(0), kept.size))
                }
            }
        }
    }

    /** The last bytes the child wrote to stderr, as text; empty unless [keepStderr] asked for some. */
    public fun stderrTail(): String = tail.load().decodeToString()

    override suspend fun read(buffer: ByteArray): Int = withContext(Dispatchers.IO) { child.stdout.read(buffer) }

    override suspend fun write(bytes: ByteArray): Unit =
        withContext(Dispatchers.IO) {
            try {
                child.stdin.write(bytes)
            } catch (e: ProcessException) {
                throw ClosedException(e.detail, e)
            }
        }

    override suspend fun close() {
        withContext(Dispatchers.IO) { child.close() }
        scope.cancel()
    }

    private companion object {
        const val STDERR_CHUNK = 4 * 1024
    }
}
