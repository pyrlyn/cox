package cox.core

import cox.protocol.CallId
import cox.protocol.Decision
import cox.protocol.Event
import cox.protocol.Job
import cox.protocol.PermissionMode
import cox.protocol.SessionId
import cox.protocol.StoreException
import cox.protocol.Tier
import cox.protocol.Usage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The state of a session that is not a fold of its events: it lasts as long as the process. */
internal class Dials(
    /** The read-only results the model saw lately. */
    val dedup: Dedup,
) {
    var overrides = Overrides()

    // The tier one turn was moved to; set for that turn only.
    var routed: Tier? = null
    var spentUsd = 0.0
    var budgetWarned = false

    // What the running subagents hold: how many there are, and the budget set aside for them.
    var subagents = 0
    var lentUsd = 0.0

    // Subagents started so far; numbers their names.
    var subagentSeq = 0
    var lastUsage: Usage? = null

    // The provider calls the session answered so far; the dedup window counts these.
    var rounds = 0

    // Completed by an interrupt. Every turn gets its own, so an interrupt between turns stops nothing.
    var interrupt = CompletableDeferred<Unit>()
    var ended = false

    // How many of the first turns the last request carried with their tool results replaced.
    var clearedTurns = 0

    // The turn a compaction last failed in.
    var compactionFailedIn: Int? = null
    val waiting = HashMap<CallId, CompletableDeferred<Decision>>()

    // The questions tools asked the person; a reply of null dismisses one.
    val questions = HashMap<CallId, CompletableDeferred<String?>>()

    // The last turn number given out. A rewind takes one of its own for the pre-images it writes, and no event
    // says so, which is why the count lives here and not in the fold.
    var turnSeq = 0
    var checkpointWarned = false

    // The turn a redo last went back to, so a second redo does not undo the first.
    var redone: Int? = null

    // Why the session's first turn is its start, for the `SessionStart` hook: taken by that turn, then null.
    var startup: String? = null

    // The repo map in every request, and whether the session already drew one or found that it has none.
    var repoMap: PlacedMap? = null
    var repoMapSettled = false

    // What a `SessionStart` hook added; every request of the session carries it in the volatile block.
    var startupContext = ""
}

/** Where an event goes. */
internal enum class Reach {
    /** The rollout, the fold and the stream: nearly every event. */
    ALL,

    /** The rollout and the fold only: what every surface already knows from the way it opened the session. */
    ROLLOUT,

    /** The stream only: what a reopened session says again and the rollout already holds. */
    STREAM,
}

/**
 * What a session and the turn it is running share: the event log with its fold, and the dials.
 *
 * Two locks, never held together. One orders the event log, so the rollout, the fold and the stream a surface
 * reads always agree on what happened and in which order. The other guards the dials and is held for a few
 * assignments at a time, so answering an approval never waits for a surface that reads slowly.
 */
internal class Live(
    val id: SessionId,
    val setup: SessionSetup,
    private val history: History,
    /** The rules of [setup], compiled once for the session. */
    val permission: Permission,
    /** What the provider calls of this session are recorded as. */
    val job: Job = Job.Main,
    // The widest mode a subagent may run in at this moment: the one its parent is in.
    private val ceiling: (suspend () -> PermissionMode)? = null,
) {
    private val out = Channel<Event>(EVENT_BUFFER)
    private val recording = Mutex()
    private val guard = Mutex()
    private val dials = Dials(Dedup(setup.config.context.dedupWindowTurns))

    val events: ReceiveChannel<Event> get() = out

    /** Where the tools may write. No configured root means the working directory, never anywhere or nowhere. */
    val roots: List<String> =
        setup.config.core.workspaceRoots
            .ifEmpty { listOf(setup.cwd) }

    /**
     * Records [event]: the rollout first, then the fold, then the stream. A caller cancelled half way would
     * leave the three disagreeing, so the step is not cancellable; a stream nobody reads any more is skipped.
     */
    suspend fun emit(
        event: Event,
        reach: Reach = Reach.ALL,
    ) {
        withContext(NonCancellable) {
            recording.withLock {
                if (reach != Reach.STREAM) {
                    val seq = setup.store.rolloutAppend(id, event)
                    history.apply(event)
                    setup.tap?.offer(seq, event)
                }
                if (reach != Reach.ROLLOUT) tell(event)
            }
        }
    }

    private suspend fun tell(event: Event) {
        try {
            out.send(event)
        } catch (_: ClosedSendChannelException) {
            // The session ended meanwhile: the event is in the rollout and nobody listens.
        }
    }

    suspend fun <T> read(block: History.() -> T): T = recording.withLock { history.block() }

    suspend fun <T> dial(block: Dials.() -> T): T = withContext(NonCancellable) { guard.withLock { dials.block() } }

    /**
     * The permission mode in force: the last one recorded, else the configured one. A subagent's is never wider than
     * what its parent runs in now, so narrowing the parent narrows the subagents already at work.
     */
    suspend fun mode(): PermissionMode {
        val own = read { permissionMode } ?: setup.config.permissions.mode
        return ceiling?.let { Permission.narrower(own, it()) } ?: own
    }

    /** Where a main turn goes now. */
    suspend fun route(confirmThink: Boolean): Routed {
        val (overrides, routed) = dial { overrides to routed }
        return routeWith(if (routed != null) overrides.copy(mainTier = routed) else overrides, confirmThink)
    }

    fun routeWith(
        overrides: Overrides,
        confirmThink: Boolean,
    ): Routed = Router.pick(setup.config, Job.Main, setup.tier, overrides, confirmThink)

    /** Indexes [text] for session search under turn [seq]; best effort, as the store's contract says. */
    suspend fun index(
        seq: Int,
        text: String,
    ) {
        try {
            setup.store.rolloutIndex(id, seq, text)
        } catch (_: StoreException) {
            // The rollout holds the text; only search misses it.
        }
    }

    /** [index] under the turn running now. */
    suspend fun index(text: String) {
        index(dial { turnSeq }, text)
    }

    /** No event leaves the session after this; what was sent can still be read. */
    fun close() {
        out.close()
    }

    private companion object {
        // What a surface may fall behind by before the loop waits for it.
        const val EVENT_BUFFER = 256
    }
}

/**
 * A fresh signal for work that an interrupt may stop, or `null` once the session ended. Fresh, because an interrupt
 * that came while nothing ran stopped nothing and must not stop what starts next.
 */
internal suspend fun Live.interruptSignal(): CompletableDeferred<Unit>? =
    dial { if (ended) null else CompletableDeferred<Unit>().also { interrupt = it } }
