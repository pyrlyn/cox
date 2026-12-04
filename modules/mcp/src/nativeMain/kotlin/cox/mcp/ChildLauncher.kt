package cox.mcp

import cox.jsonrpc.ClosedException
import cox.jsonrpc.LineTransport
import cox.jsonrpc.Pipe
import cox.jsonrpc.RpcTransport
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

/**
 * Starts stdio servers as children with piped stdin, stdout and stderr, each in a process group of its own so that
 * closing the transport stops the server and everything it started.
 */
public class ChildLauncher : Launcher {
    override fun launch(
        command: String,
        args: List<String>,
        env: Map<String, String>,
    ): RpcTransport {
        val spawn = Command(command, args)
        // The child gets exactly `env`: nothing of cox's own environment, API keys above all, leaks past the allowlist.
        envVars().map { it.first }.filter { it !in env }.forEach { spawn.envRemove(it) }
        env.forEach { (key, value) -> spawn.env(key, value) }
        val child =
            try {
                spawn.spawnPipes()
            } catch (e: ProcessException) {
                throw McpException(ClientError.Spawn(command, e.detail), e)
            }
        return LineTransport(ChildPipe(child))
    }
}

/** A child's stdin and stdout as a [Pipe]. Its stderr is read and dropped: a pipe nobody reads fills and stops it. */
internal class ChildPipe(
    private val child: PipedChild,
) : Pipe {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        scope.launch {
            val sink = ByteArray(STDERR_CHUNK)
            while (child.stderr.read(sink) >= 0) {
                // A server's log lines would corrupt the terminal cox draws on.
            }
        }
    }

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
