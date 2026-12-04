package cox.provider.sidecar.jvm

import cox.jsonrpc.ClosedException
import cox.jsonrpc.Pipe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** This process's stdin and stdout as a [Pipe]: the one connection to cox. */
internal class StdioPipe(
    private val input: InputStream,
    private val output: OutputStream,
) : Pipe {
    override suspend fun read(buffer: ByteArray): Int = withContext(Dispatchers.IO) { input.read(buffer) }

    override suspend fun write(bytes: ByteArray): Unit =
        withContext(Dispatchers.IO) {
            try {
                output.write(bytes)
                output.flush()
            } catch (e: IOException) {
                throw ClosedException(cause = e)
            }
        }

    override suspend fun close(): Unit =
        withContext(Dispatchers.IO) {
            input.close()
            output.close()
        }
}
