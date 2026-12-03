package cox.protocol

import kotlinx.serialization.Serializable
import kotlin.time.Instant

/** One line of a rollout file: an event with its place and time. */
@Serializable
public data class RolloutLine(
    /** The line's number in the file, from 1. */
    public val seq: Long,
    /** When the event was written: RFC 3339, UTC, to the millisecond. */
    public val ts: String,
    /** The event. */
    public val event: Event,
)

/** What a rollout held. */
public data class RolloutRead(
    /** Every event, in order. */
    public val events: List<Event>,
    /** The last line could not be read and was dropped: the write it belonged to was cut short. */
    public val truncated: Boolean = false,
)

/** A rollout line other than the last could not be read: the file is damaged, not merely cut short. */
public class RolloutFormatException(
    /** The line's number, from 1. */
    public val line: Int,
    cause: Throwable,
) : Exception("rollout line $line cannot be read", cause)

/** The rollout file format: JSON Lines, one [RolloutLine] per line, append-only. */
public object Rollout {
    private const val FRACTION_MARK = '.'
    private const val NO_MILLIS = ".000"
    private const val UTC_SUFFIX = "Z"

    /** The text of one line, without its newline. */
    public fun encode(line: RolloutLine): String = CoxJson.encodeToString(RolloutLine.serializer(), line)

    /**
     * Reads a whole rollout. Blank lines are skipped. A crash can cut the last write short, so one unreadable
     * last line is dropped and reported through [RolloutRead.truncated]; an unreadable line anywhere else is a
     * [RolloutFormatException].
     */
    public fun decode(text: String): RolloutRead {
        val lines =
            text
                .lineSequence()
                .withIndex()
                .filter { it.value.isNotBlank() }
                .toList()
        val events = ArrayList<Event>(lines.size)
        var truncated = false
        for ((position, numbered) in lines.withIndex()) {
            try {
                events += CoxJson.decodeFromString(RolloutLine.serializer(), numbered.value).event
            } catch (failure: IllegalArgumentException) {
                // A bad id is rejected by its type, a bad shape by the decoder; both arrive as this exception.
                if (position != lines.lastIndex) throw RolloutFormatException(numbered.index + 1, failure)
                truncated = true
            }
        }
        return RolloutRead(events, truncated)
    }

    /** [epochMillis] as the `ts` of a line. Always carries the three millisecond digits, so lines sort as text. */
    public fun timestamp(epochMillis: Long): String {
        val text = Instant.fromEpochMilliseconds(epochMillis).toString()
        return if (FRACTION_MARK in text) text else text.removeSuffix(UTC_SUFFIX) + NO_MILLIS + UTC_SUFFIX
    }
}
