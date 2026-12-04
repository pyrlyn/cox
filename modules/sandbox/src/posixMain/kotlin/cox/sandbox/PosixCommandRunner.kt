package cox.sandbox

import cox.protocol.ToolError
import cox.protocol.ToolException
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import platform.posix.EINTR
import platform.posix.SIGKILL
import platform.posix.SIGTERM
import platform.posix.errno
import platform.posix.read
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** How long a group has between `SIGTERM` and `SIGKILL`. */
private const val TERM_GRACE_MS = 2_000L
private val TERM_GRACE = TERM_GRACE_MS.milliseconds

/** How long the terminal is drained after the command's own process exited, for whatever it left running. */
private const val REAP_GRACE_MS = 500L
private val REAP_GRACE = REAP_GRACE_MS.milliseconds

/** How often the reader looks up from the terminal to see whether the run moved on. */
private const val POLL_SLICE_MS = 50

private const val READ_BUFFER = 8192

/** Chunks the reader may be ahead of the caller's output callback. */
private const val CHUNK_BACKLOG = 64

// What the reader does: read on, stop once the terminal goes quiet, or stop now.
private const val RUNNING = 0
private const val DRAINING = 1
private const val STOP = 2

/**
 * The real [CommandRunner] for macOS and Linux: a PTY, a fork whose child side is C, and the archive's run loop. The
 * blocking reads and waits run on [Dispatchers.IO] in a scope of their own, because they cannot be interrupted and
 * must outlive a cancelled caller just long enough to close the terminal and reap the process. The output callback is
 * called from [Dispatchers.IO] too.
 */
public object PosixCommandRunner : CommandRunner {
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override suspend fun run(
        command: ChildCommand,
        timeout: Duration,
        output: suspend (ByteArray) -> Unit,
    ): CommandRun {
        val start = TimeSource.Monotonic.markNow()
        val program =
            resolveProgram(command.argv.first(), command.env["PATH"], command.cwd)
                ?: throw ToolException(ToolError.Io)
        // The deadlines are wall time whatever dispatcher the caller is on. Nothing suspends between the spawn and the
        // loop that stops the child, so a cancellation always finds the child there to stop.
        return withContext(Dispatchers.IO) {
            Run(spawn(program, command), background).finish(start, timeout, output)
        }
    }
}

/** One run's state, shared by the loop, the terminal reader and the exit waiter. */
@OptIn(ExperimentalAtomicApi::class)
private class Run(
    private val child: Spawned,
    private val background: CoroutineScope,
) {
    private val pid = child.pid
    private val phase = AtomicInt(RUNNING)
    private val chunks = Channel<ByteArray>(CHUNK_BACKLOG)
    private val exit = CompletableDeferred<Unit>()
    private val raw = mutableListOf<ByteArray>()
    private var exited = false
    private var drained = false
    private var ended = false
    private var killed = false
    private var stopped: Stop? = null
    private var settled = false
    private var deadline: TimeMark = TimeSource.Monotonic.markNow()

    suspend fun finish(
        start: TimeMark,
        timeout: Duration,
        output: suspend (ByteArray) -> Unit,
    ): CommandRun {
        background.launch { readTerminal() }
        background.launch {
            // An error ends the wait as an exit does, as the archive treated it; the reap below still reports it.
            waitUnreaped(pid)
            exit.complete(Unit)
        }
        deadline = start + timeout
        val code =
            try {
                drive(output)
                settle()
            } catch (cancel: CancellationException) {
                // The caller is gone, but the group still gets SIGTERM, the grace and SIGKILL before the reap.
                withContext(NonCancellable) {
                    ended = true
                    signalGroup(pid, SIGTERM)
                    deadline = TimeSource.Monotonic.markNow() + TERM_GRACE
                    drive(null)
                    settle()
                }
                throw cancel
            } finally {
                // Anything else that ends the loop (the output callback throwing) is the archive's dropped run.
                if (!settled) abandon()
            }
        return CommandRun(concat(raw), code, stopped, start.elapsedNow())
    }

    /** The archive's select loop; [output] is null once the caller is gone and output only needs draining. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun drive(output: (suspend (ByteArray) -> Unit)?) {
        var done = exited && drained
        while (!done) {
            done =
                select {
                    if (!drained) {
                        chunks.onReceiveCatching { result ->
                            val bytes = result.getOrNull()
                            if (bytes == null) {
                                drained = true
                                exited
                            } else {
                                raw += bytes
                                output?.invoke(bytes)
                                false
                            }
                        }
                    }
                    if (!exited) {
                        exit.onAwait {
                            exited = true
                            phase.store(DRAINING)
                            deadline = TimeSource.Monotonic.markNow() + REAP_GRACE
                            drained
                        }
                    }
                    onTimeout(-deadline.elapsedNow()) { timerFired() }
                }
        }
    }

    private fun timerFired(): Boolean {
        val done =
            when {
                exited -> {
                    // The shell is gone but something it started still holds the terminal.
                    signalGroup(pid, SIGKILL)
                    true
                }

                !ended -> {
                    ended = true
                    stopped = Stop.TIMED_OUT
                    signalGroup(pid, SIGTERM)
                    false
                }

                !killed -> {
                    killed = true
                    signalGroup(pid, SIGKILL)
                    false
                }

                else -> {
                    true
                }
            }
        if (!done) deadline = TimeSource.Monotonic.markNow() + TERM_GRACE
        return done
    }

    /**
     * Stops the reader, ends a stopped run with `SIGKILL` to the group even if its shell went down on `SIGTERM`, then
     * reaps: the reap frees the pid, and with it the group id, so it comes after the last signal to the group and
     * nothing signals [pid] once it ran.
     */
    private fun settle(): Int? {
        settled = true
        phase.store(STOP)
        chunks.cancel()
        if (!exited || ended) signalGroup(pid, SIGKILL)
        return if (exited) {
            reap(pid)
        } else {
            reapDetached()
            null
        }
    }

    /** A run that failed mid-way: nothing of it may outlive the call. */
    private fun abandon() {
        settled = true
        phase.store(STOP)
        chunks.cancel()
        signalGroup(pid, SIGKILL)
        reapDetached()
    }

    // A leader still alive was just sent SIGKILL; it is collected off the caller's path.
    private fun reapDetached() {
        background.launch { reap(pid) }
    }

    /** Reads the terminal until the run stops, or the terminal goes quiet once the command exited; then closes it. */
    @OptIn(ExperimentalForeignApi::class)
    private suspend fun readTerminal() {
        val buffer = ByteArray(READ_BUFFER)
        try {
            var chunk = nextChunk(buffer)
            while (chunk != null) {
                if (chunk.isNotEmpty()) chunks.send(chunk)
                chunk = nextChunk(buffer)
            }
        } finally {
            chunks.close()
            // The slave stays open until here: macOS discards what the master has not read once the last slave
            // closes, so a quick `echo ok` would otherwise exit before its output arrived.
            closeDescriptor(child.slave)
            closeDescriptor(child.master)
        }
    }

    /**
     * The next bytes within one poll slice: empty when the terminal stayed quiet while the command runs, null once the
     * reader should stop (the run stopped, the terminal went quiet after the exit, or it hung up).
     */
    @OptIn(ExperimentalAtomicApi::class)
    private fun nextChunk(buffer: ByteArray): ByteArray? {
        val now = phase.load()
        val count =
            when {
                now == STOP -> 0
                readable(child.master, POLL_SLICE_MS) -> readOnce(buffer)
                now == DRAINING -> 0
                else -> return ByteArray(0)
            }
        return if (count > 0) buffer.copyOf(count) else null
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun readOnce(buffer: ByteArray): Int {
        while (true) {
            val count = buffer.usePinned { read(child.master, it.addressOf(0), buffer.size.convert()) }.toInt()
            if (count >= 0 || errno != EINTR) return count
        }
    }

    private fun concat(parts: List<ByteArray>): ByteArray {
        val out = ByteArray(parts.sumOf { it.size })
        var at = 0
        for (part in parts) {
            part.copyInto(out, at)
            at += part.size
        }
        return out
    }
}
