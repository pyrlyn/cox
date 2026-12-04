package cox.session

import cox.protocol.PresenceStatus
import cox.protocol.SessionId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

private const val NOW = 100_000L
private const val RECENT = 5L
private const val KEPT = 12

/** Reading the other sessions' records: whose they are, how old, and what a reader leaves behind. */
class PresencesTest {
    private val files = FakePresenceFiles()
    private val me = SessionId.new()

    @Test
    fun othersLeaveOutMeAndOtherProjectsAndMarkTheSilentStopped() {
        val peer = SessionId.new()
        val stale = SessionId.new()
        val elsewhere = SessionId.new()
        files.put(peerRecord(me, "/w", NOW))
        files.put(peerRecord(peer, "/w", NOW - RECENT))
        files.put(peerRecord(stale, "/w", NOW - Presences.STALE_SECS - 1))
        files.put(peerRecord(elsewhere, "/other", NOW))
        val seen = Presences.others(files, "/w", me, NOW)
        assertEquals(listOf(peer, stale), seen.map { it.session })
        assertEquals(listOf(PresenceStatus.ACTIVE, PresenceStatus.STOPPED), seen.map { it.status })
    }

    @Test
    fun aRecordSilentForADayIsSweptAndWhatDoesNotParseIsSkipped() {
        val gone = SessionId.new()
        val peer = SessionId.new()
        files.put(peerRecord(gone, "/w", NOW - Presences.SWEEP_SECS - 1))
        files.put(peerRecord(peer, "/w", NOW))
        files.write("broken.json", "{not json".encodeToByteArray())
        files.write("${SessionId.new()}.tmp", "{}".encodeToByteArray())
        assertEquals(listOf(peer), Presences.others(files, "/w", me, NOW).map { it.session })
        assertNull(files.record(gone))
        // Another process's half-written or foreign file is not this reader's to delete.
        assertNotNull(files.files["broken.json"])
    }

    @Test
    fun anEditedPathMovesToTheEndAndOnlyTheNewestAreKept() {
        assertEquals(listOf("b", "a"), Presences.touch(listOf("a", "b"), "a"))
        val many = (1..KEPT).map { "f$it" }
        assertEquals(many.drop(1) + "new", Presences.touch(many, "new"))
    }

    @Test
    fun aMissingFolderListsNobody() {
        assertEquals(emptyList(), Presences.others(FakePresenceFiles(), "/w", me, NOW))
    }
}
