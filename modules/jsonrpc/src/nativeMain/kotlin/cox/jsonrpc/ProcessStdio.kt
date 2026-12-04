package cox.jsonrpc

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext

/** This process's stdin and stdout. Nothing else may write to stdout while it serves: every byte there is protocol. */
public class ProcessStdio : Pipe {
    override suspend fun read(buffer: ByteArray): Int =
        withContext(Dispatchers.IO) { stdinRead(buffer).let { if (it <= 0) -1 else it } }

    override suspend fun write(bytes: ByteArray): Unit =
        withContext(Dispatchers.IO) {
            var at = 0
            while (at < bytes.size) {
                val count = stdoutWrite(bytes, at)
                if (count <= 0) throw ClosedException("stdout closed")
                at += count
            }
        }

    // The process's own descriptors outlive the server; the client hanging up is what ends it.
    override suspend fun close(): Unit = Unit
}

/** Bytes read from descriptor 0 into [buffer]; 0 or less at the end or on an error. */
internal expect fun stdinRead(buffer: ByteArray): Int

/** Bytes of [bytes] from [offset] written to descriptor 1; 0 or less when it is gone. */
internal expect fun stdoutWrite(
    bytes: ByteArray,
    offset: Int,
): Int
