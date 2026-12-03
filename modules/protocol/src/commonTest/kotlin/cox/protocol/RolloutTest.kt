package cox.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RolloutTest {
    private val turn = TurnId("01ARZ3NDEKTSV4RRFFQ69G5FAV")
    private val first = Event.Notice(Level.INFO, "first")
    private val second = Event.TurnDone(turn, StopReason.EndTurn)

    private fun line(
        seq: Long,
        event: Event,
    ): String = Rollout.encode(RolloutLine(seq, Rollout.timestamp(1_700_000_000_000 + seq), event))

    @Test
    fun aLineIsOneJsonObjectWithSeqTsAndEvent() {
        assertEquals(
            """{"seq":1,"ts":"2023-11-14T22:13:20.001Z","event":{"type":"notice","level":"info","text":"first"}}""",
            line(1, first),
        )
    }

    @Test
    fun aRolloutReadsBackInOrder() {
        val read = Rollout.decode(line(1, first) + "\n" + line(2, second) + "\n")

        assertEquals(listOf(first, second), read.events)
        assertFalse(read.truncated)
    }

    @Test
    fun blankLinesAreSkipped() {
        val read = Rollout.decode("\n" + line(1, first) + "\n\n   \n" + line(2, second) + "\n\n")

        assertEquals(listOf(first, second), read.events)
    }

    @Test
    fun anEmptyRolloutHasNoEvents() {
        assertEquals(RolloutRead(emptyList()), Rollout.decode(""))
    }

    @Test
    fun aLastLineCutShortIsDroppedAndReported() {
        val whole = line(2, second)
        val read = Rollout.decode(line(1, first) + "\n" + whole.take(whole.length / 2))

        assertEquals(listOf(first), read.events)
        assertTrue(read.truncated)
    }

    @Test
    fun anUnreadableLineInTheMiddleIsAnError() {
        val failure =
            assertFailsWith<RolloutFormatException> {
                Rollout.decode(line(1, first) + "\n{not json\n" + line(3, second) + "\n")
            }

        assertEquals(2, failure.line)
    }

    @Test
    fun aLineWithABadIdIsUnreadableToo() {
        val bad = line(2, second).replace(turn.value, "not-a-ulid")

        assertFailsWith<RolloutFormatException> { Rollout.decode(bad + "\n" + line(3, first)) }
        assertTrue(Rollout.decode(line(1, first) + "\n" + bad).truncated)
    }

    @Test
    fun aTimestampAlwaysCarriesMilliseconds() {
        assertEquals("2023-11-14T22:13:20.000Z", Rollout.timestamp(1_700_000_000_000))
        assertEquals("2023-11-14T22:13:20.120Z", Rollout.timestamp(1_700_000_000_120))
        assertEquals("1970-01-01T00:00:00.000Z", Rollout.timestamp(0))
    }
}
