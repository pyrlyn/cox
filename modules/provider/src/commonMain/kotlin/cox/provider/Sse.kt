package cox.provider

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** One Server-Sent Event, reduced to what a stream state machine needs. */
public data class SseFrame(
    /** The event name; `null` when the frame had no `event:` line, or named the default type `message`. */
    public val event: String?,
    /** The payload; several `data:` lines are joined with a newline. */
    public val data: String,
    /** The newest `id:` the stream has sent so far, which a reconnecting client sends back; `null` before one. */
    public val id: String? = null,
)

/**
 * Server-Sent Events framing, written once so the bugs of the format (a frame split across chunks, a multi-line
 * `data:`, a missing `event:`) are tested once and not once per wire. Follows the event stream interpretation of
 * the HTML standard. Written here because the format is forty lines of rules and no approved library reads it.
 *
 * Feed it the bytes as they arrive; it returns the frames each chunk completed. A frame the stream ended in the
 * middle of is dropped, as the standard says.
 */
public class SseParser {
    private var pending = ByteArray(0)
    private var first = true

    // A carriage return ended the previous chunk: a line feed that opens the next one belongs to it.
    private var afterReturn = false
    private var event = ""
    private val data = StringBuilder()
    private var hasData = false
    private var lastId: String? = null

    /** Takes the next chunk of the body. */
    public fun feed(chunk: ByteArray): List<SseFrame> {
        val frames = mutableListOf<SseFrame>()
        val bytes = pending + chunk
        var start = 0
        var at = 0
        while (at < bytes.size) {
            val byte = bytes[at]
            if (afterReturn && byte == LINE_FEED && at == start) {
                start = at + 1
            } else if (byte == LINE_FEED || byte == CARRIAGE_RETURN) {
                line(bytes.decodeToString(start, at), frames)
                start = at + 1
            }
            afterReturn = byte == CARRIAGE_RETURN
            at += 1
        }
        pending = bytes.copyOfRange(start, bytes.size)
        return frames
    }

    private fun line(
        raw: String,
        frames: MutableList<SseFrame>,
    ) {
        val text = if (first) raw.removePrefix(BYTE_ORDER_MARK) else raw
        first = false
        when {
            text.isEmpty() -> {
                dispatch(frames)
            }

            text.startsWith(COLON) -> {}

            else -> {
                field(text.substringBefore(COLON), text.substringAfter(COLON, "").removePrefix(" "))
            }
        }
    }

    private fun field(
        name: String,
        value: String,
    ) {
        when (name) {
            "event" -> {
                event = value
            }

            "data" -> {
                if (hasData) data.append('\n')
                data.append(value)
                hasData = true
            }

            // An id with a NUL in it is ignored by the standard.
            "id" -> {
                if (NUL !in value) lastId = value
            }

            else -> {}
        }
    }

    private fun dispatch(frames: MutableList<SseFrame>) {
        if (hasData) {
            val name = event.takeUnless { it.isEmpty() || it == DEFAULT_EVENT }
            frames += SseFrame(name, data.toString(), lastId?.takeIf { it.isNotEmpty() })
        }
        event = ""
        data.clear()
        hasData = false
    }

    private companion object {
        const val LINE_FEED = '\n'.code.toByte()
        const val CARRIAGE_RETURN = '\r'.code.toByte()
        const val COLON = ":"
        const val NUL = '\u0000'
        const val DEFAULT_EVENT = "message"

        // Written as a code point: the character itself is invisible in an editor.
        const val BYTE_ORDER_MARK_CODE = 0xFEFF
        val BYTE_ORDER_MARK = Char(BYTE_ORDER_MARK_CODE).toString()
    }
}

/** The frames of a body as it streams. */
public fun Flow<ByteArray>.sseFrames(): Flow<SseFrame> =
    flow {
        val parser = SseParser()
        collect { chunk -> parser.feed(chunk).forEach { emit(it) } }
    }

/** The frames of a whole body already in memory: fixtures and tests, through the same parser as the live path. */
public fun parseSse(body: String): List<SseFrame> = SseParser().feed(body.encodeToByteArray())
