package cox.tui

import cox.protocol.CallId
import cox.protocol.SessionId
import cox.protocol.ToolCall
import cox.protocol.Why
import cox.render.SyntaxTheme
import cox.render.Theme

/**
 * The one modal slot: a band above the composer that takes the keys, or an overlay drawn in place of the
 * transcript. K6c gives each only the keys and the drawing a session needs to go on; the modal, picker and overlay
 * slices draw them as the archive did.
 */
public sealed interface Modal {
    /** Whether it is drawn over the transcript rather than as a band above the composer. */
    public val overlay: Boolean get() = false

    /**
     * A tool call waiting for the user's decision; [agent] names the subagent asking. [editing] is a bash command as
     * `e` has rewritten it so far, and [scroll] the first row of a long proposed diff that `PageDown` has reached.
     */
    public data class Approval(
        public val call: ToolCall,
        public val why: Why,
        public val agent: String? = null,
        public val editing: String? = null,
        public val scroll: Int = 0,
    ) : Modal

    /**
     * `ask_user`, or an MCP server's elicitation when [agent] is `mcp:<server>`: blocks the call until a key answers
     * or dismisses it. [input] is the free-text answer typed so far.
     */
    public data class Question(
        public val call: CallId,
        public val question: String,
        public val options: List<String>,
        public val agent: String? = null,
        public val input: String = "",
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

    /**
     * `/agents`: one row per sibling session and per background task. [ids] pairs each row with the session `Enter`
     * fetches the rollout of; a task has no resumable id, so its entry is `null`.
     */
    public data class Agents(
        public val rows: List<String>,
        public val ids: List<SessionId?>,
        public val selected: Int = 0,
    ) : Modal {
        override val overlay: Boolean get() = true
    }

    /** A sibling session's rollout replayed into cells, drawn read-only, [scroll] lines from the top. */
    public data class Transcript(
        public val cells: List<Cell>,
        public val scroll: Int = 0,
    ) : Modal {
        override val overlay: Boolean get() = true
    }

    /** A plugin's full-screen overlay, drawn from its last render; only `Esc` closes it. */
    public data class Plugin(
        public val id: String,
    ) : Modal {
        override val overlay: Boolean get() = true
    }

    /** A plugin waiting for approval at session open: `y` grants its whole list at this digest, `n` skips it. */
    public data class PluginGrant(
        public val dialog: PluginGrantDialog,
    ) : Modal

    /** `/plugin remove`'s confirmation, the one irreversible plugin action. */
    public data class PluginRemove(
        public val id: String,
        public val keepData: Boolean,
    ) : Modal

    /** The theme editor; `Esc` puts back [before], [beforeDark] and [beforeSyntax], what was drawn when it opened. */
    public data class EditTheme(
        public val editor: ThemeEditor,
        public val before: Theme,
        public val beforeDark: Boolean,
        public val beforeSyntax: SyntaxTheme,
    ) : Modal
}
