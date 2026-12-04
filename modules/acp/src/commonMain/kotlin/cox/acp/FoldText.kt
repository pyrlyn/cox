package cox.acp

import cox.protocol.Event
import cox.protocol.ItemId
import cox.protocol.ItemKind
import cox.sanitize.sanitize

/**
 * The agent's message and thought of the moment. ACP streams both as chunks with no end marker, so one ends when
 * another kind of update arrives or the turn does.
 */
internal class FoldText {
    private sealed interface Open {
        data object None : Open

        class Message(
            val item: ItemId,
        ) : Open

        class Thought(
            val item: ItemId,
            val firstMs: Long,
            var lastMs: Long,
        ) : Open
    }

    private var open: Open = Open.None

    /** A message chunk: it extends the open message, or closes what is open and starts one. */
    fun message(text: String): List<Event> {
        val current = open
        if (current is Open.Message) return listOf(Event.TextDelta(current.item, sanitize(text)))
        val item = ItemId.new()
        open = Open.Message(item)
        return close(current) + Event.ItemStarted(item, ItemKind.AssistantMessage("")) +
            Event.TextDelta(item, sanitize(text))
    }

    /** A thought chunk at [atMs]: it extends the open thought, or closes what is open and starts one. */
    fun thought(
        text: String,
        atMs: Long,
    ): List<Event> {
        val current = open
        if (current is Open.Thought) {
            current.lastMs = atMs
            return listOf(Event.ThinkingDelta(current.item, sanitize(text)))
        }
        val item = ItemId.new()
        open = Open.Thought(item, atMs, atMs)
        return close(current) + Event.ItemStarted(item, ItemKind.Thinking("")) +
            Event.ThinkingDelta(item, sanitize(text))
    }

    /** Ends the growing message or thought, if any. */
    fun close(): List<Event> {
        val current = open
        open = Open.None
        return close(current)
    }

    private fun close(item: Open): List<Event> =
        when (item) {
            Open.None -> {
                emptyList()
            }

            is Open.Message -> {
                listOf(Event.ItemDone(item.item))
            }

            is Open.Thought -> {
                val thought = (item.lastMs - item.firstMs).coerceAtLeast(0)
                listOf(Event.ThinkingDone(item.item, thought), Event.ItemDone(item.item))
            }
        }
}
