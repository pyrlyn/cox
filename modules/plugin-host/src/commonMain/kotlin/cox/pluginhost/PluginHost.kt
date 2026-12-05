package cox.pluginhost

import cox.pluginapi.AbiJson
import cox.pluginapi.InitIn
import cox.pluginapi.InitOut
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.completeWith
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationStrategy
import kotlin.concurrent.Volatile
import kotlin.time.Duration

/** An export with the ABI types of its input and its output, for [PluginHost]'s JSON calls. */
public class PluginExport<I, O>(
    public val name: String,
    public val input: SerializationStrategy<I>,
    public val output: DeserializationStrategy<O>,
)

/** The queue a call waits in. */
public enum class Lane {
    /** Served first: something in the core is waiting on the answer (hooks, decisions, tools, render, commands). */
    CONTROL,

    /** Served only when the control queue is empty. */
    EVENT,
}

/**
 * A loaded plugin: one worker that owns the instance and serves two queues, control before events. Calls into one
 * plugin run one at a time, different plugins run in parallel, and a slow plugin never holds a core thread (the
 * archive's `PluginHost`). The worker runs on the IO pool, one call at a time, rather than on a thread of its own:
 * closing a dedicated Kotlin/Native thread waited up to a second for it to wake.
 *
 * A call's deadline is gas (see [CallBudget]), so a call that passed it fails as [PluginError.Timeout] when the
 * guest runs out, and a host function that blocks is not stopped by it.
 */
public class PluginHost internal constructor(
    public val id: String,
    private val instance: PluginInstance,
    /** The plugin's own call budget; every deadline is cut to it. */
    public val callCap: Duration,
) : AutoCloseable {
    private class Job(
        val export: String,
        val input: ByteArray,
        val gas: Long,
    ) {
        val reply = CompletableDeferred<ByteArray?>()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1, "cox-plugin-$id"))
    private val control = Channel<Job>(CONTROL_DEPTH, onUndeliveredElement = ::stopped)
    private val events = Channel<Job>(EVENT_DEPTH, onUndeliveredElement = ::stopped)

    init {
        scope.launch { serve() }
    }

    /**
     * Calls [export] with [input], waiting at most [deadline] (never more than [callCap]) once the worker starts it.
     * Null when the plugin does not have [export]: every export but `cox_init` is optional. Throws [PluginError].
     */
    public suspend fun call(
        lane: Lane,
        export: String,
        input: ByteArray,
        deadline: Duration,
    ): ByteArray? {
        val job = Job(export, input, CallBudget.gas(minOf(deadline, callCap)))
        val queue = if (lane == Lane.CONTROL) control else events
        val sent = queue.trySend(job)
        when {
            sent.isClosed -> throw PluginError.Stopped()
            sent.isFailure -> throw PluginError.Busy()
        }
        return job.reply.await()
    }

    /** [call] with JSON in and out, as the ABI's payloads travel. */
    public suspend fun <I, O> call(
        lane: Lane,
        export: PluginExport<I, O>,
        input: I,
        deadline: Duration,
    ): O? {
        val bytes = AbiJson.encodeToString(export.input, input).encodeToByteArray()
        val output = call(lane, export.name, bytes, deadline) ?: return null
        return try {
            AbiJson.decodeFromString(export.output, output.decodeToString())
        } catch (malformed: IllegalArgumentException) {
            // kotlinx's SerializationException is one too.
            throw PluginError.Payload(malformed.message ?: export.name, malformed)
        }
    }

    // Set by `stop` and never cleared; read from whichever thread holds a frozen tool.
    @Volatile
    private var stopped = false

    /**
     * Marks this plugin removed (`/plugin remove`): [isStopped] answers true from here on, so a tool frozen in the
     * session's prefix answers "plugin removed" instead of calling into deleted files. Idempotent. It closes nothing:
     * the worker keeps serving until [close] at session end, since the session's tools, hooks and tap still hold it.
     */
    public fun stop() {
        stopped = true
    }

    /** Whether [stop] has been called. */
    public fun isStopped(): Boolean = stopped

    /** Calls the required `cox_init` under the plugin's own call budget. */
    public suspend fun init(input: InitIn): InitOut =
        call(Lane.CONTROL, INIT, input, callCap) ?: throw PluginError.MissingExport(INIT_EXPORT)

    /**
     * Stops the worker without waiting for it. Calls still queued and every later call fail with
     * [PluginError.Stopped]; a call already running still answers its caller, within its gas.
     */
    override fun close() {
        // Cancelling a queue hands each call still in it to `stopped`, and so does a cancelled `select`.
        control.cancel()
        events.cancel()
        scope.cancel()
    }

    private fun stopped(job: Job) {
        job.reply.completeExceptionally(PluginError.Stopped())
    }

    private suspend fun serve() {
        while (true) {
            // `select` prefers its first clause, which puts control calls ahead of events.
            val job =
                select {
                    control.onReceive { it }
                    events.onReceive { it }
                }
            // Whatever the call throws goes to its caller; the worker serves the next one.
            job.reply.completeWith(runCatching { instance.call(job.export, job.input, job.gas) })
        }
    }

    public companion object {
        /** Control lane depth: hooks, decisions, tools, provider, render, commands. */
        public const val CONTROL_DEPTH: Int = 16

        /** Event lane depth; the drop-oldest ring above it is the event tap's (K7d). */
        public const val EVENT_DEPTH: Int = 256

        /** The one export every plugin must have. */
        public const val INIT_EXPORT: String = "cox_init"

        private val INIT = PluginExport(INIT_EXPORT, InitIn.serializer(), InitOut.serializer())
    }
}
