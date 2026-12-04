package cox.serve

import cox.protocol.SessionId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import process.Command
import process.ProcessException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

// The supervisor's bookkeeping (docs/design/serve.md D3, D7): one slot per resident session, each exit fed to the
// restart policy with the uptime measured here, restarts as timed events, the cap of 16 workers, and the shutdown
// that ends every worker before it kills the stragglers. Apart from Worker so the decisions read without the process
// plumbing.

/** At most this many workers run at once (D3); no config key in the first cut. */
public const val CAP: Int = 16

/** How long `end` may take before the kill (D7), in seconds. */
private const val GRACE_SECONDS = 10

/** Why `open` started no worker. */
public sealed class SuperviseException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    /** [CAP] workers already run. */
    public class Cap : SuperviseException("cox serve already runs $CAP sessions; end one before opening another")

    /** The worker program did not start. */
    public class Spawn(
        cause: ProcessException,
    ) : SuperviseException("could not start the worker: ${cause.message}", cause)

    /** The worker exited without answering `open`. */
    public class NoReply : SuperviseException("the worker exited before it opened the session")

    /** The worker answered `open` with [error]. */
    public class Refused(
        public val error: String,
    ) : SuperviseException("the worker could not open the session: $error")
}

/** How workers are started and stopped. */
public data class Options(
    val program: String,
    val args: List<String>,
    /** How long `end` may take before the kill (D7). */
    val grace: Duration,
    /** A ceiling on the policy's restart delay, so a test need not wait out the real backoff. */
    val maxRestartDelay: Duration,
) {
    public companion object {
        /** `program serve --worker`; production passes its own executable, never a program found on `PATH` (D3). */
        public fun worker(program: String): Options =
            Options(program, listOf("serve", "--worker"), GRACE_SECONDS.seconds, Duration.INFINITE)
    }
}

/** A session as the supervisor lists it. */
public enum class Status {
    /** A worker serves it. */
    RUNNING,

    /** Crashed and waiting out its restart delay. */
    RESTARTING,

    /** The policy gave up; only an explicit `open` tries it again. */
    FAILED,
}

private sealed interface State {
    data class Running(
        val worker: Worker,
    ) : State

    /** The serial of the worker that died, so a stale timer cannot restart a session reopened meanwhile. */
    data class Waiting(
        val serial: Long,
    ) : State

    data object Failed : State
}

private class Slot(
    val cwd: String,
    val theme: String,
    val policy: Policy,
    var state: State,
)

/** Each names a worker by its serial. */
private sealed interface Event {
    val serial: Long

    /** It exited; [success] for status 0. */
    data class Exited(
        override val serial: Long,
        val success: Boolean,
    ) : Event

    /** Its restart delay is over. */
    data class Restart(
        override val serial: Long,
    ) : Event

    /** As a restart, it answered `open` with an error. */
    data class Refused(
        override val serial: Long,
    ) : Event
}

/**
 * Owns every worker. Its calls come from one coroutine at a time, as `&mut self` made them in the archive; worker
 * readers and timers run in [scope] and only post events.
 */
public class Supervisor(
    private val options: Options,
    private val scope: CoroutineScope,
) {
    private val slots = LinkedHashMap<SessionId, Slot>()
    private val events = Channel<Event>(Channel.UNLIMITED)
    private val timers = mutableListOf<Job>()
    private var serial = 0L

    /** Every resident session and its state. */
    public fun list(): List<Pair<SessionId, Status>> = slots.map { (id, slot) -> id to slot.state.status }

    /**
     * Starts a worker for a new session in [cwd], or for [resume]'s. A failed session starts over with a fresh failure
     * count (D3). Throws [SuperviseException].
     */
    public suspend fun open(
        cwd: String,
        resume: SessionId?,
        theme: String,
    ): SessionId {
        // Already resident: the router turns this into `attach`.
        if (resume != null && slots[resume]?.state.let { it != null && it != State.Failed }) return resume
        if (slots.values.count { it.state != State.Failed } >= CAP) throw SuperviseException.Cap()
        val (worker, reply) = spawn(openLine(cwd, resume, theme))
        val session = reply.await().session()
        slots[session] = Slot(cwd, theme, Policy(), State.Running(worker))
        return session
    }

    /** Handles the next worker exit or due restart. */
    public suspend fun watch() {
        handle(events.receive())
    }

    /**
     * Watches workers until [stop] returns (SIGINT or SIGTERM in production), then shuts down. Returns how many
     * workers needed the kill. An event taken before [stop] returned is handled to its end, so no restart is dropped
     * half way with a worker nobody tracks.
     */
    public suspend fun run(stop: suspend () -> Unit): Int {
        coroutineScope {
            val stopped = async { stop() }
            var running = true
            while (running) {
                select {
                    stopped.onAwait { running = false }
                    events.onReceive { handle(it) }
                }
            }
        }
        return shutdown()
    }

    /** Sends `end` to every worker, waits up to the grace, then kills the rest (D7). Returns how many were killed. */
    public suspend fun shutdown(): Int {
        timers.forEach { it.cancel() }
        timers.clear()
        val deadline = TimeSource.Monotonic.markNow() + options.grace
        val alive = mutableSetOf<Long>()
        for ((id, slot) in slots) {
            val worker = (slot.state as? State.Running)?.worker ?: continue
            withTimeoutOrNull(-deadline.elapsedNow()) { worker.end(id) }
            alive += worker.serial
        }
        withTimeoutOrNull(-deadline.elapsedNow()) { events.awaitExits(alive) }
        val killed = alive.size
        alive.forEach { worker(it)?.second?.kill() }
        events.awaitExits(alive)
        slots.clear()
        return killed
    }

    private suspend fun spawn(open: String): Pair<Worker, Deferred<Opened?>> {
        val serial = ++serial
        val command = Command(options.program, options.args)
        return try {
            Worker.spawn(scope, command, serial, open) { events.trySend(Event.Exited(serial, it)) }
        } catch (e: ProcessException) {
            throw SuperviseException.Spawn(e)
        }
    }

    /** The running worker with [serial], and its session. */
    private fun worker(serial: Long): Pair<SessionId, Worker>? =
        slots.firstNotNullOfOrNull { (id, slot) ->
            (slot.state as? State.Running)?.worker?.takeIf { it.serial == serial }?.let { id to it }
        }

    private suspend fun handle(event: Event) {
        when (event) {
            is Event.Exited -> {
                worker(event.serial)?.let { (id, worker) ->
                    decide(id, event.serial, worker.started.elapsedNow(), event.success)
                }
            }

            is Event.Restart -> {
                restart(event.serial)
            }

            is Event.Refused -> {
                worker(event.serial)?.second?.kill()
            }
        }
    }

    private fun decide(
        id: SessionId,
        serial: Long,
        uptime: Duration,
        clean: Boolean,
    ) {
        val slot = slots[id] ?: return
        when (val decision = slot.policy.onExit(uptime, clean)) {
            Decision.Done -> {
                slots.remove(id)
            }

            Decision.GiveUp -> {
                slot.state = State.Failed
            }

            is Decision.Restart -> {
                slot.state = State.Waiting(serial)
                val wait = minOf(decision.delay, options.maxRestartDelay)
                timers.removeAll { it.isCompleted }
                timers +=
                    scope.launch {
                        delay(wait)
                        events.trySend(Event.Restart(serial))
                    }
            }
        }
    }

    /**
     * Reopens the session with `resume` and leaves it idle: the turn that was running when the worker died is not run
     * again (D3).
     */
    private suspend fun restart(dead: Long) {
        val (id, slot) = slots.entries.firstOrNull { (it.value.state as? State.Waiting)?.serial == dead } ?: return
        try {
            val (worker, reply) = spawn(openLine(slot.cwd, id, slot.theme))
            // The reply is awaited off the event loop. A worker that cannot reopen the session stays up with none, so
            // it is killed and its exit counts as one more failure.
            scope.launch { if (reply.await() is Opened.Refused) events.trySend(Event.Refused(worker.serial)) }
            slot.state = State.Running(worker)
        } catch (_: SuperviseException.Spawn) {
            decide(id, dead, Duration.ZERO, false)
        }
    }
}

/** Takes events until every worker in [alive] has exited; the other events no longer matter at shutdown. */
private suspend fun ReceiveChannel<Event>.awaitExits(alive: MutableSet<Long>) {
    while (alive.isNotEmpty()) (receive() as? Event.Exited)?.let { alive -= it.serial }
}

private val State.status: Status
    get() =
        when (this) {
            is State.Running -> Status.RUNNING
            is State.Waiting -> Status.RESTARTING
            State.Failed -> Status.FAILED
        }

/** The session a worker's `open` reply names; throws [SuperviseException] for no reply or a refusal. */
private fun Opened?.session(): SessionId =
    when (this) {
        null -> throw SuperviseException.NoReply()
        is Opened.Refused -> throw SuperviseException.Refused(error)
        is Opened.Session -> id
    }
