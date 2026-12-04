package cox.session

import cox.protocol.CallId
import cox.protocol.Event
import cox.protocol.Presence
import cox.protocol.PresenceStatus
import cox.protocol.SessionId
import cox.protocol.Store
import kotlin.concurrent.Volatile

/**
 * Keeps one session's presence record current. The archive wrote it from a hook; this loop calls no hook yet (K7),
 * and every event a session records passes through its store first, so the record follows the rollout instead:
 * [watching] is the store the session is given. Every surface opens through the session assembly, so `cox run -p`
 * shows up as the terminal UI does.
 */
internal class PresenceWriter(
    private val parts: PresenceParts,
    private val files: PresenceFiles,
    private val cwd: String,
    private val project: String,
) {
    @Volatile
    private var record: Presence? = null

    // Only the session's own events reach here, and the core records them one at a time.
    private val edits = mutableMapOf<CallId, String>()

    /** [store], with every event of this writer's session also moving the record. */
    fun watching(store: Store): Store = Watched(store, this)

    /** Writes the first record of [session]: idle, before its first turn. */
    fun begin(session: SessionId) {
        record = Presence(session, parts.pid, cwd, project, PresenceStatus.IDLE, 0, emptyList(), now())
        save()
    }

    /** Moves the record on [event] when it is one of [session]'s, the one [begin] named; a subagent's is not. */
    fun see(
        session: SessionId,
        event: Event,
    ) {
        val current = record?.takeIf { it.session == session } ?: return
        val next = fold(current, event) ?: return
        record = next.copy(updated = now())
        save()
    }

    /** The other sessions of this project; none before [begin]. */
    fun others(): List<Presence> = record?.let { Presences.others(files, project, it.session, now()) }.orEmpty()

    /** Takes the record away: the session is over. */
    fun end() {
        record?.let { files.remove(Presences.name(it.session)) }
        record = null
    }

    private fun fold(
        record: Presence,
        event: Event,
    ): Presence? =
        when (event) {
            is Event.TurnStarted -> {
                record.copy(status = PresenceStatus.ACTIVE, turn = record.turn + 1)
            }

            is Event.ToolCallRequested -> {
                Presences.editedPath(event.call)?.let { edits[event.call.id] = it }
                record.copy(status = PresenceStatus.ACTIVE)
            }

            is Event.ApprovalRequired -> {
                record.copy(status = PresenceStatus.WAITING)
            }

            // Once answered, the approved call runs: the siblings would otherwise flag a long build as waiting.
            is Event.ApprovalDecided -> {
                record.copy(status = PresenceStatus.ACTIVE)
            }

            is Event.ToolCallDone -> {
                val path = edits.remove(event.callId)?.takeIf { event.result.ok }
                val touched = path?.let { Presences.touch(record.touched, it) } ?: record.touched
                record.copy(status = PresenceStatus.ACTIVE, touched = touched)
            }

            is Event.TurnDone -> {
                record.copy(status = PresenceStatus.IDLE)
            }

            else -> {
                null
            }
        }

    private fun save() {
        record?.let { files.write(Presences.name(it.session), Presences.encode(it)) }
    }

    private fun now(): Long = parts.clock.now().epochSeconds
}

/** The store a session writes through, which also hands each event of its own to the presence writer. */
private class Watched(
    private val inner: Store,
    private val writer: PresenceWriter,
) : Store by inner {
    override suspend fun rolloutAppend(
        session: SessionId,
        event: Event,
    ): Long = inner.rolloutAppend(session, event).also { writer.see(session, event) }
}
