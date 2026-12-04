package cox.mcp

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.io.Buffer
import kotlinx.io.indexOf
import kotlinx.io.readByteArray
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** How JSON-RPC messages travel between cox and one MCP peer. */
public interface McpTransport {
    /**
     * Sends one message. Throws [ClosedException] once the far side is gone; an HTTP transport throws
     * [UnauthorizedException] when the server wants a token.
     */
    public suspend fun send(message: JsonObject)

    /** The next message from the far side, or `null` once it is gone. */
    public suspend fun receive(): JsonObject?

    /** Ends the connection; a stdio server's process is stopped with it. Safe to call twice. */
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
 * MCP's stdio framing over a [Pipe]: one JSON object per line, UTF-8, no embedded newlines. A line that is not a
 * JSON object is skipped, because some servers log to stdout and one stray line must not end the session.
 */
public class LineTransport(
    private val pipe: Pipe,
) : McpTransport {
    private val writing = Mutex()
    private val pending = Buffer()
    private val chunk = ByteArray(CHUNK)

    override suspend fun send(message: JsonObject) {
        val line = (message.toString() + "\n").encodeToByteArray()
        writing.withLock { pipe.write(line) }
    }

    override suspend fun receive(): JsonObject? {
        var message: JsonObject? = null
        while (message == null) {
            val line = nextLine() ?: break
            message = parseObject(line)
        }
        return message
    }

    override suspend fun close(): Unit = pipe.close()

    /** The next complete line, or what is left once the stream ends; `null` at the end. */
    private suspend fun nextLine(): String? {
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

        fun parseObject(line: String): JsonObject? =
            try {
                line.takeIf { it.isNotBlank() }?.let { Json.parseToJsonElement(it) as? JsonObject }
            } catch (_: SerializationException) {
                null
            }
    }
}
