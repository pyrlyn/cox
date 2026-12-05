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
 * that is not a JSON object is skipped, because some peers log to stdout and one stray line must not end the session.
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
 * that prints one JSON line per event without speaking JSON-RPC.
 */
public class PipeLines(
    private val pipe: Pipe,
) {
    private val pending = Buffer()
    private val chunk = ByteArray(CHUNK)

    /** The next complete line, or what is left once the stream ends; `null` at the end. */
    public suspend fun next(): String? {
        var at = pending.indexOf(NEWLINE)
        while (at < 0) {
            val count = pipe.read(chunk)
            if (count < 0) break
            pending.write(chunk, 0, count)
            at = pending.indexOf(NEWLINE)
        }
        return when {
            at >= 0 -> pending.readByteArray(at.toInt()).decodeToString().also { pending.skip(1) }
            pending.size > 0 -> pending.readByteArray().decodeToString()
            else -> null
        }
    }

    private companion object {
        const val CHUNK = 16 * 1024
        const val NEWLINE = '\n'.code.toByte()
    }
}
