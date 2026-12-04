package cox.tui

import cox.protocol.CallId
import cox.protocol.ToolCall
import cox.protocol.Why

/**
 * The one modal slot: a band above the composer that takes the keys, or an overlay drawn in place of the
 * transcript. K6c gives each only the keys and the drawing a session needs to go on; the modal, picker and overlay
 * slices draw them as the archive did.
 */
public sealed interface Modal {
    /** Whether it is drawn over the transcript rather than as a band above the composer. */
    public val overlay: Boolean get() = false

    /** A tool call waiting for the user's decision; [agent] names the subagent asking. */
    public data class Approval(
        public val call: ToolCall,
        public val why: Why,
        public val agent: String? = null,
    ) : Modal

    /** `ask_user`: blocks the turn until a key answers or dismisses it. */
    public data class Question(
        public val call: CallId,
        public val question: String,
        public val options: List<String>,
        public val agent: String? = null,
    ) : Modal

    /** A list to choose from: files, commands, history, sessions. */
    public data class Choose(
        public val picker: Picker,
    ) : Modal

    /** `Ctrl+G`: the working tree's diff, [scroll] lines from the top. */
    public data class Diff(
        public val text: String,
        public val scroll: Int = 0,
    ) : Modal {
        override val overlay: Boolean get() = true
    }

    /** `?` on an empty composer: the keymap by context. */
    public data object Help : Modal {
        override val overlay: Boolean get() = true
    }

    /** `/context`: the last request's window and split. */
    public data object Context : Modal {
        override val overlay: Boolean get() = true
    }
}
