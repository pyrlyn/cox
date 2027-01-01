package cox.jsonrpc

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.io.Buffer
import kotlinx.io.indexOf
import kotlinx.io.readByteArray
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** How JSON-RPC messages travel between two peers. */
public interface RpcTransport {
    /** Sends one message. Throws [ClosedException] once the far side is gone. */
    public suspend fun send(message: JsonObject)

    /** The next message from the far side, or `null` once it is gone. */
    public suspend fun receive(): JsonObject?

    /** Ends the connection. Safe to call twice. */
    public suspend fun close()
}

/** A byte stream both ways: a child's stdin and stdout, or this process's own. */
public interface Pipe {
    /** Reads into [buffer]: the count read, or -1 at end of stream. */
    public suspend fun read(buffer: ByteArray): Int

    /** Writes all of [bytes]; throws [ClosedException] once the far side stopped reading. */
    public suspend fun write(bytes: ByteArray)

    /** Closes both directions. */
    public suspend fun close()
}

/**
 * The stdio framing MCP and ACP share over a [Pipe]: one JSON object per line, UTF-8, no embedded newlines. A line
 * that is not a JSON object is skipped, because some peers log to stdout and one stray line must not end the session;
 * so is a line too long for [PipeLines].
 */
public class LineTransport(
    private val pipe: Pipe,
) : RpcTransport {
    private val writing = Mutex()
    private val lines = PipeLines(pipe)

    override suspend fun send(message: JsonObject) {
        val line = (message.toString() + "\n").encodeToByteArray()
        writing.withLock { pipe.write(line) }
    }

    override suspend fun receive(): JsonObject? {
        var message: JsonObject? = null
        while (message == null) {
            val line = lines.next() ?: break
            message = parseObject(line)
        }
        return message
    }

    override suspend fun close(): Unit = pipe.close()

    private companion object {
        fun parseObject(line: String): JsonObject? =
            try {
                line.takeIf { it.isNotBlank() }?.let { Json.parseToJsonElement(it) as? JsonObject }
            } catch (_: SerializationException) {
                null
            }
    }
}

/**
 * The lines of what [pipe] reads, UTF-8, without their `\n`: the stdio framing of [LineTransport], and of a program
 * that prints one JSON line per event without speaking JSON-RPC. A line of more than [maxLine] bytes is dropped as it
 * arrives, so a peer that never ends its line cannot fill the memory; reading goes on after the next `\n`.
 */
public class PipeLines(
    private val pipe: Pipe,
    private val maxLine: Int = MAX_LINE,
) {
    private val pending = Buffer()
    private val chunk = ByteArray(CHUNK)

    // The start of `pending` that is known to hold no newline, so a long line is not searched again for every chunk.
    private var searched = 0L

    /** The next complete line, or what is left once the stream ends; `null` at the end. */
    public suspend fun next(): String? {
        var dropping = false
        var at = newline()
        while (at < 0 || dropping || at > maxLine) {
            if (at >= 0) {
                skip(at + 1)
                dropping = false
            } else {
                dropping = dropping || pending.size > maxLine
                if (dropping) skip(pending.size)
                val count = pipe.read(chunk)
                if (count < 0) break
                pending.write(chunk, 0, count)
            }
            at = newline()
        }
        return when {
            at >= 0 -> pending.readByteArray(at.toInt()).decodeToString().also { skip(1) }
            pending.size > 0 -> pending.readByteArray().decodeToString().also { searched = 0 }
            else -> null
        }
    }

    private fun newline(): Long = pending.indexOf(NEWLINE, searched).also { if (it < 0) searched = pending.size }

    private fun skip(count: Long) {
        pending.skip(count)
        searched = 0
    }

    private companion object {
        // Room for an image or a file in one message, far from what a process can hold.
        const val MAX_LINE = 16 * 1024 * 1024
        const val CHUNK = 16 * 1024
        const val NEWLINE = '\n'.code.toByte()
    }
}
