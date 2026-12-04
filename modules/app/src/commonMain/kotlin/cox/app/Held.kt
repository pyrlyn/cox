package cox.app

import cox.protocol.SessionId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The sessions one server holds and the pumps that stream them to its client. */
internal class Held(
    private val out: SendChannel<Line>,
    private val scope: CoroutineScope,
) {
    private val sessions = LinkedHashMap<SessionId, LiveSession>()

    /** Opened or attached by the last call; their pumps start after its response. */
    private val fresh = mutableListOf<LiveSession>()

    /** Detached or ended by the last call; told after its response. */
    private val ended = mutableListOf<SessionId>()

    /**
     * One per attached session. A detach waits until its pump stopped: a batch it had already pulled must not reach
     * the client after the snapshot that supersedes it.
     */
    private val pumps = HashMap<SessionId, Job>()

    private var forwarder: Job? = null

    /** The sessions held here. */
    val ids: Set<SessionId> get() = sessions.keys

    fun live(session: SessionId): LiveSession = sessions[session] ?: throw AppException.notOpen(session)

    /** Takes [live] in and answers as `open` does; its pump starts once the answer is out. */
    fun opened(live: LiveSession): Reply {
        val reply = Reply.Opened(live.id, live.snapshot(), live.warnings)
        adopt(live)
        return reply
    }

    fun adopt(live: LiveSession): SessionId {
        sessions[live.id] = live
        fresh += live
        return live.id
    }

    /** Streams a held session again from its snapshot. The old pump stops first, so the snapshot is the newest. */
    suspend fun attach(session: SessionId): Reply {
        val live = live(session)
        stopPump(session)
        return opened(live)
    }

    /** `close`: the controller keeps folding, so `attach` can answer from it. */
    suspend fun close(session: SessionId) {
        if (stopPump(session)) ended += session
    }

    /** `end`: a running pump flushes what is queued and sends `ended` itself. */
    fun end(session: SessionId) {
        val live = sessions.remove(session) ?: throw AppException.notOpen(session)
        live.end()
        if (pumps[session]?.isCompleted != false) ended += session
    }

    /** Starts the pumps of the last call's sessions and tells the client what it ended. */
    suspend fun settle() {
        fresh.forEach { live -> pumps[live.id] = scope.pump(live, out) }
        fresh.clear()
        ended.forEach { out.send(notification(ServerEvent.Ended(it))) }
        ended.clear()
    }

    /** Pushes the host's events to the client until serving stops. */
    fun forward(events: ReceiveChannel<ServerEvent>) {
        forwarder = scope.launch { for (event in events) out.send(notification(event)) }
    }

    /**
     * Ends every session and waits for the pumps, so only the writer still holds the queue afterwards. `end` rather
     * than `close`: nobody is left to reattach, and a shell a turn detached would otherwise outlive the process.
     */
    suspend fun stop() {
        withContext(NonCancellable) {
            sessions.values.forEach { it.end() }
            forwarder?.cancelAndJoin()
            pumps.values.forEach { it.cancelAndJoin() }
        }
    }

    /** Whether a pump was still streaming [session]. */
    private suspend fun stopPump(session: SessionId): Boolean {
        val pump = pumps.remove(session) ?: return false
        val running = pump.isActive
        pump.cancelAndJoin()
        return running
    }
}
