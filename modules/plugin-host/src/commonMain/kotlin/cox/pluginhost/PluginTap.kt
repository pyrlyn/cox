package cox.pluginhost

import cox.pluginapi.Effects
import cox.pluginapi.EventBatch
import cox.protocol.CoxJson
import cox.protocol.Event
import cox.protocol.EventTap
import cox.protocol.Level
import cox.sanitize.scrub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import kotlin.time.Duration

/**
 * What receives a batch of events: a plugin's `cox_on_event`. Apart from [PluginHost] so the rings can be tested
 * against a consumer that is slow on purpose. Answers `null` when the plugin has no `cox_on_event`.
 */
internal fun interface Consumer {
    suspend fun onEvent(batch: EventBatch): Effects?
}

/**
 * The session's event tap (the archive's `events.rs` and `SessionTap`): every recorded event folds the shared
 * [SessionContext], then goes to each plugin that subscribed to its kind and was granted it, through a ring of
 * [RING] that drops the oldest when full. One coroutine per plugin hands its ring to `cox_on_event` a batch at a
 * time. [offer] never waits on a plugin: it takes a ring's lock for one push, and the pump holds it only to swap the
 * ring out, never while the plugin runs, so a slow plugin loses its oldest events and the turn goes on.
 *
 * After each event that is not itself a notice, the notices the plugins queued are handed to [notices], which the
 * session emits from a coroutine of its own: an offer runs inside the session's emit and must not emit itself. Until
 * [start], an offer only folds the context, as the archive's tap was set only once the session was built.
 */
public class PluginTap internal constructor(
    private val context: SessionContext,
    private val drain: () -> List<Pair<Level, String>>,
    private val notices: (List<Pair<Level, String>>) -> Unit,
) : EventTap,
    AutoCloseable {
    private val feeds = ArrayList<Feed>()
    private val pumps = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val started = Shared(false)

    /**
     * Feeds [consumer] the event kinds in [kinds]. [env] is the plugin's environment, where `Effects.notices` queue as
     * `cox_notify`'s do; [redraw] is asked after an `Effects.redraw`. A plugin with no kinds gets no pump.
     */
    internal fun attach(
        id: String,
        consumer: Consumer,
        env: HostEnv,
        kinds: Set<String>,
        redraw: (String) -> Unit,
    ) {
        if (kinds.isEmpty()) return
        val feed = Feed(id, kinds)
        feeds += feed
        pumps.launch { pump(feed, consumer, env, redraw) }
    }

    /** From here on events reach the plugins and their notices are drained. */
    public fun start() {
        started.modify { true to Unit }
    }

    override fun offer(
        seq: Long,
        event: Event,
    ) {
        context.fold(event)
        if (!started.value) return
        if (feeds.isNotEmpty()) fanOut(seq, event)
        // Not after a notice: a plugin answering every notice with one would feed itself without end.
        if (event is Event.Notice) return
        val drained = drain()
        if (drained.isNotEmpty()) notices(drained)
    }

    /** Stops every pump; a batch already inside its plugin finishes within its deadline and is not waited for. */
    override fun close() {
        feeds.forEach { it.close() }
        pumps.cancel()
    }

    private fun fanOut(
        seq: Long,
        event: Event,
    ) {
        val json = scrubbed(CoxJson.encodeToJsonElement(Event.serializer(), event))
        val kind = (json as? JsonObject)?.get(TYPE)?.jsonPrimitive?.content ?: return
        feeds.filter { kind in it.kinds }.forEach { it.push(seq.toULong(), json) }
    }

    private suspend fun pump(
        feed: Feed,
        consumer: Consumer,
        env: HostEnv,
        redraw: (String) -> Unit,
    ) {
        while (feed.wake.receiveCatching().isSuccess) {
            feed.take()?.let { deliver(feed, it, consumer, env, redraw) }
        }
    }

    private suspend fun deliver(
        feed: Feed,
        batch: EventBatch,
        consumer: Consumer,
        env: HostEnv,
        redraw: (String) -> Unit,
    ) {
        val effects =
            try {
                consumer.onEvent(batch)
            } catch (_: PluginError) {
                // Fail open: the batch is lost, and the plugin keeps its subscription for the next one.
                return
            }
        // Subscribed without the export: stop queueing for it, which also ends the pump.
        if (effects == null) return feed.close()
        // A full queue refuses the rest, as it does `cox_notify`.
        for (notice in effects.notices) {
            if (env.notify(notice.level, notice.text) != null) break
        }
        // After the notices, so a redraw shows them.
        if (effects.redraw) redraw(feed.id)
    }

    /** One plugin's side of the tap: the kinds it gets and its ring. */
    private class Feed(
        val id: String,
        val kinds: Set<String>,
    ) {
        private val ring = Shared(Ring())
        val wake = Channel<Unit>(Channel.CONFLATED)

        fun push(
            seq: ULong,
            event: JsonElement,
        ) {
            if (ring.modify { if (it.closed) it to false else it.push(seq, event) to true }) wake.trySend(Unit)
        }

        fun take(): EventBatch? = ring.modify { it.take() }

        fun close() {
            ring.modify { it.copy(closed = true) to Unit }
            wake.close()
        }
    }

    /** Waiting events with their rollout sequence numbers, and how many were dropped since the last take. */
    internal data class Ring(
        val events: List<Pair<ULong, JsonElement>> = emptyList(),
        val dropped: ULong = 0u,
        val closed: Boolean = false,
    ) {
        fun push(
            seq: ULong,
            event: JsonElement,
        ): Ring =
            if (events.size >= RING) {
                copy(events = events.drop(1) + (seq to event), dropped = dropped + 1u)
            } else {
                copy(events = events + (seq to event))
            }

        /** Everything waiting as one batch, with the drop count since the last take; an empty ring has none. */
        fun take(): Pair<Ring, EventBatch?> {
            if (events.isEmpty()) return this to null
            val batch = EventBatch(events.first().first, dropped, events.map { it.second })
            return copy(events = emptyList(), dropped = 0u) to batch
        }
    }

    public companion object {
        /** Events one plugin can have waiting. */
        public const val RING: Int = PluginHost.EVENT_DEPTH

        /** The export a batch goes to. */
        public const val ON_EVENT: String = "cox_on_event"

        private const val TYPE = "type"

        /** A batch's deadline, cut to the plugin's call budget. */
        public val BATCH_DEADLINE: Duration = Deadlines.EVENTS

        /** The kinds a plugin receives: what `InitOut.subscribe` asked for and its `events:<kind>` lines allow. */
        public fun subscriptions(
            subscribe: List<String>,
            granted: Set<String>,
        ): Set<String> {
            val allowed = granted.filter { it.startsWith(EVENTS_PREFIX) }.map { it.removePrefix(EVENTS_PREFIX) }.toSet()
            return subscribe.filter { it in allowed }.toSet()
        }

        private const val EVENTS_PREFIX = "events:"

        // A plugin sees what the rollout would show after redaction: every string in the event is scrubbed.
        private fun scrubbed(json: JsonElement): JsonElement =
            when (json) {
                is JsonObject -> JsonObject(json.mapValues { (_, value) -> scrubbed(value) })
                is JsonArray -> JsonArray(json.map(::scrubbed))
                is JsonPrimitive -> if (json.isString) JsonPrimitive(scrub(json.content)) else json
            }
    }
}
