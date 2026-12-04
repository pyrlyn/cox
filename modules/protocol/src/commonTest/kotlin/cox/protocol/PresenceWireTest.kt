package cox.protocol

import kotlin.test.Test
import kotlin.test.assertEquals

private const val PEER = "01ARZ3NDEKTSV4RRFFQ69G5FAV"
private const val PID = 7L
private const val TURN = 3
private const val UPDATED = 100_000L

// serde_json's output for the archive's record: its field order, no spaces, no `worktree` when it is `None`.
private const val ARCHIVE =
    """{"session":"$PEER","pid":7,"cwd":"/w","project":"/w","status":"active","turn":3,""" +
        """"touched":["src/x.rs"],"updated":100000}"""

/** The presence record is the archive's JSON byte for byte, so either side reads what the other wrote. */
class PresenceWireTest {
    private val record =
        Presence(SessionId(PEER), PID, "/w", "/w", PresenceStatus.ACTIVE, TURN, listOf("src/x.rs"), UPDATED)

    @Test
    fun aRecordIsWrittenAsTheArchiveWroteIt() {
        assertEquals(ARCHIVE, CoxJson.encodeToString(Presence.serializer(), record))
        val inWorktree = record.copy(worktree = "/wt/a")
        val text = CoxJson.encodeToString(Presence.serializer(), inWorktree)
        assertEquals(ARCHIVE.dropLast(1) + ""","worktree":"/wt/a"}""", text)
    }

    @Test
    fun anArchiveRecordReadsBackWithEveryStatus() {
        assertEquals(record, CoxJson.decodeFromString(Presence.serializer(), ARCHIVE))
        PresenceStatus.entries.forEach { status ->
            val word = status.name.lowercase()
            val text = ARCHIVE.replace("\"active\"", "\"$word\"")
            assertEquals(status, CoxJson.decodeFromString(Presence.serializer(), text).status)
        }
        // A field a later version adds is skipped, as serde skips it.
        val later = ARCHIVE.dropLast(1) + ""","model":"x"}"""
        assertEquals(record, CoxJson.decodeFromString(Presence.serializer(), later))
    }
}
