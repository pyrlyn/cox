package cox.session

import cox.protocol.CoxJson
import cox.protocol.Presence
import cox.protocol.PresenceStatus
import cox.protocol.SessionId
import kotlin.time.Clock
import kotlin.time.Instant

/** A presence folder in memory, so a test never writes under a real home. */
internal class FakePresenceFiles : PresenceFiles {
    val files = linkedMapOf<String, ByteArray>()

    override fun names(): List<String> = files.keys.toList()

    override fun read(name: String): ByteArray? = files[name]

    override fun write(
        name: String,
        bytes: ByteArray,
    ) {
        files[name] = bytes
    }

    override fun remove(name: String) {
        files.remove(name)
    }

    /** [session]'s record as written, or `null` when there is none. */
    fun record(session: SessionId): Presence? =
        files["$session.json"]?.let { CoxJson.decodeFromString(Presence.serializer(), it.decodeToString()) }

    /** Writes [record] as another process would. */
    fun put(record: Presence) = write("${record.session}.json", Presences.encode(record))
}

/** A clock a test moves by hand. */
internal class TestClock(
    var seconds: Long,
) : Clock {
    override fun now(): Instant = Instant.fromEpochSeconds(seconds)
}

internal const val TEST_PID = 7L
internal const val PEER_TURN = 3

/** Another session's record, the archive's test record: active on turn 3, editing `src/x.rs`. */
internal fun peerRecord(
    session: SessionId,
    project: String,
    updated: Long,
): Presence =
    Presence(session, TEST_PID, project, project, PresenceStatus.ACTIVE, PEER_TURN, listOf("src/x.rs"), updated)
