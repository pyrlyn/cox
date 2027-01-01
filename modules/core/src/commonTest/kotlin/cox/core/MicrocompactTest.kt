package cox.core

import cox.protocol.ArchiveId
import cox.protocol.ArchiveRef
import cox.protocol.CallId
import cox.protocol.Content
import cox.protocol.ContextConfig
import cox.protocol.Message
import cox.protocol.Role
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertSame

private const val KIB = 1024
private const val MESSAGES_PER_TURN = 4

/** Old tool results become markers in the request (the archive's T8.2), many at once and not turn by turn. */
class MicrocompactTest {
    /** A conversation of whole turns: a question, a call, its result, an answer. */
    private class Talk {
        val messages = ArrayList<Message>()
        val starts = ArrayList<Int>()
        val archives = LinkedHashMap<CallId, ArchiveRef>()

        fun turn(
            result: String,
            isError: Boolean = false,
            archived: Boolean = true,
        ): Talk {
            val call = CallId.new()
            starts += messages.size
            if (archived) archives[call] = ArchiveRef(ArchiveId.new(), result.length.toLong())
            messages += Message(Role.USER, listOf(Content.Text("go")))
            messages += Message(Role.ASSISTANT, listOf(Content.ToolUse(call, "read", JsonObject(emptyMap()))))
            messages += Message(Role.USER, listOf(Content.ToolResult(call, result, isError)))
            messages += Message(Role.ASSISTANT, listOf(Content.Text("done")))
            return this
        }

        fun cleared(
            after: Int,
            keep: Int = 1,
        ): Microcompact.Cleared =
            Microcompact(ContextConfig(keepTurns = keep, microcompactAfterTurns = after))
                .clear(messages, starts, archives)

        fun marker(
            turn: Int,
            kib: Int,
        ): String = "[old result cleared; $kib KiB archived; expand #${archives.values.elementAt(turn).id}]"
    }

    private fun talk(vararg results: String): Talk = results.fold(Talk()) { talk, result -> talk.turn(result) }

    private val big = "x".repeat(2 * KIB)
    private val small = "y".repeat(KIB / 2)

    private fun results(cleared: Microcompact.Cleared): List<String> = toolResultsIn(cleared.messages).map { it.second }

    @Test
    fun oldResultsBecomeMarkersAndEveryCallStaysAnswered() {
        val talk = Talk().turn(big).turn(big, isError = true).turn(big)
        val cleared = talk.cleared(after = 1)

        val expected = listOf(false to talk.marker(0, 2), true to talk.marker(1, 2), false to big)
        assertEquals(expected, toolResultsIn(cleared.messages))
        assertEquals(emptyList(), unansweredToolUses(cleared.messages))
        assertEquals(2, cleared.turns)
        assertEquals(talk.messages.size, cleared.messages.size)
    }

    @Test
    fun theKeptTurnsAndTheRunningTurnStayWhole() {
        val talk = talk(big, big, big)

        assertEquals(listOf(talk.marker(0, 2), big, big), results(talk.cleared(after = 0, keep = 2)))
        assertEquals(listOf(talk.marker(0, 2), talk.marker(1, 2), big), results(talk.cleared(after = 0, keep = 0)))
        assertSame(talk.messages, talk.cleared(after = MESSAGES_PER_TURN).messages)
    }

    @Test
    fun aShortResultAndAnUnarchivedOneStay() {
        val talk =
            Talk()
                .turn(big)
                .turn("ok")
                .turn(big, archived = false)
                .turn(big)

        assertEquals(listOf(talk.marker(0, 2), "ok", big, big), results(talk.cleared(after = 1)))
    }

    /** One small old result is not worth reading the long rest of the conversation uncached. */
    @Test
    fun aClearingWaitsUntilItIsWorthTheUncachedRead() {
        val talk = talk(small, big, big)
        assertEquals(0, talk.cleared(after = 2).turns)

        talk.turn(big)
        assertEquals(2, talk.cleared(after = 2).turns)
    }

    /** Between two clearings each request extends the one before it, and a past clearing is never taken back. */
    @Test
    fun theSentConversationOnlyGrowsExceptWhenTurnsAreCleared() {
        val talk = Talk()
        var before = talk.turn(big).cleared(after = AFTER)
        val steps = ArrayList<Int>()
        repeat(TURNS) {
            val now = talk.turn(big).cleared(after = AFTER)
            if (now.turns == before.turns) {
                assertEquals(before.messages, now.messages.take(before.messages.size))
            } else {
                assertNotEquals(before.messages, now.messages.take(before.messages.size))
                steps += now.turns
            }
            before = now
        }

        // Turns of one size: three at a time, while the archive rewrote the conversation in every turn.
        assertEquals(listOf(3, 6, 9, 12, 15), steps)
    }

    @Test
    fun aConversationWithoutTurnsIsLeftAlone() {
        val talk = talk(big, big, big)
        talk.starts.clear()

        assertSame(talk.messages, talk.cleared(after = 1).messages)
    }

    private companion object {
        const val TURNS = 20
        const val AFTER = 6
    }
}
