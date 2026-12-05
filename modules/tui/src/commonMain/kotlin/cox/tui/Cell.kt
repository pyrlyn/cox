package cox.tui

import cox.protocol.ItemId
import cox.protocol.Level
import cox.protocol.ToolCall
import cox.protocol.ToolResult

/**
 * One transcript entry. A [done] cell leaves the live region for the terminal's own scrollback
 * ([State.takeFinished]); a streaming one holds everything after it in the region.
 */
public sealed interface Cell {
    /** Whether the cell can no longer change. */
    public val done: Boolean

    /** The plain text the copy keys send: the cell's own string, not its drawn, wrapped form. */
    public val text: String

    /** What the user sent, with the names of its attachments; the bytes stay with the item. */
    public data class User(
        override val text: String,
        public val attachments: List<String> = emptyList(),
    ) : Cell {
        override val done: Boolean get() = true
    }

    /** A reply, streaming until [finished]; a plugin may draw it once it is ([render]). */
    public data class Assistant(
        public val item: ItemId,
        override val text: String,
        public val finished: Boolean = false,
        public val render: ItemRender = ItemRender.Builtin,
    ) : Cell {
        // A render on its way holds the cell in view, so it never reaches the scrollback drawn the wrong way.
        override val done: Boolean get() = finished && render !is ItemRender.Pending
    }

    /** A thought, drawn as one count line until `Ctrl+T` shows it whole. */
    public data class Thinking(
        public val item: ItemId,
        override val text: String,
        public val finished: Boolean = false,
    ) : Cell {
        override val done: Boolean get() = finished
    }

    /**
     * A tool call's card. [started] is the tick it was requested at, so elapsed time is ticks; [user] marks a
     * composer `!` line rather than a call the model asked for; a plugin may draw its body once it ends ([render]).
     */
    public data class Tool(
        public val call: ToolCall,
        public val output: String = "",
        public val result: ToolResult? = null,
        public val started: Long = 0,
        public val user: Boolean = false,
        public val render: ItemRender = ItemRender.Builtin,
    ) : Cell {
        override val done: Boolean get() = result != null && render !is ItemRender.Pending
        override val text: String get() = output
    }

    /** A line from the core or the UI itself, tagged with its level. */
    public data class Notice(
        public val level: Level,
        override val text: String,
    ) : Cell {
        override val done: Boolean get() = true
    }

    /** A failure; a [fatal] one ended the session. */
    public data class Error(
        override val text: String,
        public val fatal: Boolean,
    ) : Cell {
        override val done: Boolean get() = true
    }

    /** A compaction summary standing in for the turns it replaced. */
    public data class Summary(
        override val text: String,
    ) : Cell {
        override val done: Boolean get() = true
    }

    /**
     * A message to or from a background task, its [label] and [text] already sanitized where the event arrived;
     * [fromTask] when the task itself spoke.
     */
    public data class TaskMessage(
        public val label: String,
        override val text: String,
        public val fromTask: Boolean,
    ) : Cell {
        override val done: Boolean get() = true
    }
}
