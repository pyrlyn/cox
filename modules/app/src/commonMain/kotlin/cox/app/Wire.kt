package cox.app

import cox.protocol.CoxJson

/**
 * The app-server protocol version every line carries. A peer refuses a line with another version instead of guessing
 * at its shape.
 */
public const val WIRE_VERSION: UInt = 1u

/** Why a received line could not be read. */
public class WireException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/** [line] as one JSON object and a newline: JSON escapes every newline inside strings, so a line never splits. */
public fun encode(line: Line): String = CoxJson.encodeToString(Line.serializer(), line) + "\n"

/**
 * One received line, refused when it is not a protocol line or its version is not ours. A trailing `\r` is dropped
 * with the rest of the line's end, so a client that writes `\r\n` reads the same as one that writes `\n`.
 */
public fun decode(text: String): Line {
    val line =
        try {
            CoxJson.decodeFromString(Line.serializer(), text.trimEnd())
        } catch (e: IllegalArgumentException) {
            // A SerializationException is one, and so is the failure of an id that is not a ULID in its own check.
            throw WireException("not a protocol line: ${e.message}", e)
        }
    if (line.v != WIRE_VERSION) throw WireException("protocol version ${line.v}, expected $WIRE_VERSION")
    return line
}

/** Every tag a line can carry, for the check that no message is named after a secret. */
internal val wireTags: List<String>
    get() =
        Line
            .serializer()
            .descriptor
            .getElementDescriptor(1)
            .let { d -> List(d.elementsCount, d::getElementName) } +
            CallSerializer.tags + ReplySerializer.tags + OutcomeSerializer.tags + ServerEventSerializer.tags
