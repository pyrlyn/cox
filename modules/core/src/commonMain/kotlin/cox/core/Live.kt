package cox.core

import cox.protocol.CallId
import cox.protocol.Decision
import cox.protocol.Event
import cox.protocol.Job
import cox.protocol.PermissionMode
import cox.protocol.SessionId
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
internal class Dials {
    var overrides = Overrides()

    // The tier one turn was moved to; set for that turn only.
    var routed: Tier? = null
    var spentUsd = 0.0
    var budgetWarned = false
    var lastUsage: Usage? = null

    // Completed by an interrupt. Every turn gets its own, so an interrupt between turns stops nothing.
    var interrupt = CompletableDeferred<Unit>()
    var ended = false
    val waiting = HashMap<CallId, CompletableDeferred<Decision>>()

    // The questions tools asked the person; a reply of null dismisses one.
    val questions = HashMap<CallId, CompletableDeferred<String?>>()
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
) {
    private val out = Channel<Event>(EVENT_BUFFER)
    private val recording = Mutex()
    private val guard = Mutex()
    private val dials = Dials()

    val events: ReceiveChannel<Event> get() = out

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
                    setup.store.rolloutAppend(id, event)
                    history.apply(event)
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

    /** The permission mode in force: the last one recorded, else the configured one. */
    suspend fun mode(): PermissionMode = read { permissionMode } ?: setup.config.permissions.mode

    /** Where a main turn goes now. */
    suspend fun route(confirmThink: Boolean): Routed {
        val (overrides, routed) = dial { overrides to routed }
        return routeWith(if (routed != null) overrides.copy(mainTier = routed) else overrides, confirmThink)
    }

    fun routeWith(
        overrides: Overrides,
        confirmThink: Boolean,
    ): Routed = Router.pick(setup.config, Job.Main, setup.tier, overrides, confirmThink)

    /** No event leaves the session after this; what was sent can still be read. */
    fun close() {
        out.close()
    }

    private companion object {
        // What a surface may fall behind by before the loop waits for it.
        const val EVENT_BUFFER = 256
    }
}
