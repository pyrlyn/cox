package cox.core

import cox.protocol.CallId
import cox.protocol.CoxJson
import cox.protocol.Event
import cox.protocol.ItemId
import cox.protocol.ItemKind
import cox.protocol.ProviderError
import cox.protocol.ProviderEvent
import cox.protocol.ProviderException
import cox.protocol.StopReason
import cox.protocol.Usage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.takeWhile
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlin.time.ComparableTimeMark

/** A tool call as the model asked for it. */
internal class Requested(
    val id: CallId,
    val name: String,
    val input: JsonElement,
    // Opaque, and bound to the model that wrote it: sent back with the call, never read.
    val signature: String?,
)

/**
 * One answer of a provider, as it streams: forwards the text, and collects the tool calls, the usage and the way
 * it ended.
 *
 * Reasoning streams into an item of its own, and the answer's item opens only once the thought is over, at the
 * first text or tool call or at the end, so every surface lists a thought ahead of the reply it led to.
 */
internal class Reply(
    private val live: Live,
) {
    val assistant: ItemId = ItemId.new()
    val calls = ArrayList<Requested>()
    var usage: Usage? = null
        private set
    var stop: StopReason? = null
        private set
    var error: ProviderError? = null
        private set

    private val said = StringBuilder()

    /** The answer's text so far. */
    val text: String get() = said.toString()

    private var replying = false
    private var thought: Thought? = null
    private var building: Building? = null

    /** Takes [stream] to its end, or to the first error it reports. */
    suspend fun collect(stream: Flow<ProviderEvent>) {
        try {
            stream
                .takeWhile {
                    take(it)
                    error == null
                }.collect()
        } catch (failure: ProviderException) {
            error = failure.error
        }
        endThought()
        startReply()
    }

    /** Ends what an interrupted stream left open. */
    suspend fun close() {
        endThought()
        if (replying) live.emit(Event.ItemDone(assistant))
    }

    private suspend fun take(event: ProviderEvent) {
        // What a provider says about the call itself (its model, a retry) is not part of the answer and may
        // come ahead of the thought.
        val answers = event !is ProviderEvent.MessageStart && event !is ProviderEvent.Retrying
        if (answers && event !is ProviderEvent.ThinkingDelta) {
            endThought()
            startReply()
        }
        when (event) {
            is ProviderEvent.TextDelta -> {
                said.append(event.text)
                live.emit(Event.TextDelta(assistant, event.text))
            }

            is ProviderEvent.ThinkingDelta -> {
                think(event.text)
            }

            is ProviderEvent.Stop -> {
                stop = event.stop
            }

            is ProviderEvent.Usage -> {
                usage = event.usage
            }

            is ProviderEvent.Error -> {
                error = event.error
            }

            else -> {
                build(event)
            }
        }
    }

    private fun build(event: ProviderEvent) {
        when (event) {
            is ProviderEvent.ToolUseStart -> {
                building = Building(event.id, event.name)
            }

            is ProviderEvent.ToolUseSignature -> {
                building?.signature = event.signature
            }

            is ProviderEvent.ToolUseInputDelta -> {
                building?.input?.append(event.text)
            }

            ProviderEvent.ToolUseEnd -> {
                building?.let { calls += it.finish() }
                building = null
            }

            else -> {}
        }
    }

    private suspend fun think(text: String) {
        val now = live.setup.timeSource.markNow()
        val open =
            thought?.also { it.last = now } ?: Thought(ItemId.new(), now).also {
                thought = it
                live.emit(Event.ItemStarted(it.item, ItemKind.Thinking(text = "", signature = null)))
            }
        live.emit(Event.ThinkingDelta(open.item, text))
    }

    private suspend fun endThought() {
        val done = thought ?: return
        thought = null
        live.emit(Event.ThinkingDone(done.item, (done.last - done.first).inWholeMilliseconds))
        live.emit(Event.ItemDone(done.item))
    }

    private suspend fun startReply() {
        if (replying) return
        replying = true
        live.emit(Event.ItemStarted(assistant, ItemKind.AssistantMessage(text = "")))
    }

    // The thought still growing: the time it took is the gap between its first delta and its latest.
    private class Thought(
        val item: ItemId,
        val first: ComparableTimeMark,
    ) {
        var last: ComparableTimeMark = first
    }

    private class Building(
        val id: CallId,
        val name: String,
    ) {
        val input = StringBuilder()
        var signature: String? = null

        // Input that is not JSON is the model's mistake; the tool gets null and says what it wanted.
        fun finish(): Requested {
            val parsed =
                try {
                    CoxJson.parseToJsonElement(input.toString())
                } catch (_: SerializationException) {
                    JsonNull
                }
            return Requested(id, name, parsed, signature)
        }
    }
}
