package cox.tui

import cox.protocol.SessionId
import cox.protocol.Submission
import kotlinx.serialization.json.JsonObject

/** The only effects [update] asks for; the runtime performs them. */
public sealed interface Cmd {
    public data class Submit(
        public val submission: Submission,
    ) : Cmd

    public data object Quit : Cmd

    /** `/clear`: leave for a fresh session. */
    public data object Clear : Cmd

    /** `/fork [turn]`: leave for a child session with the history up to [turn], or all of it. */
    public data class Fork(
        public val turn: Int?,
    ) : Cmd

    /** `/handoff <objective>`: leave for a child session seeded with a summary of this one. */
    public data class Handoff(
        public val objective: String,
    ) : Cmd

    /** OSC 52; asked for only when the terminal draws it. */
    public data class Copy(
        public val text: String,
    ) : Cmd

    public data class Fetch(
        public val ask: Ask,
    ) : Cmd

    /** OSC 9;4 tab progress; asked for only when the terminal draws it, and only on a change. */
    public data class ShowProgress(
        public val progress: Progress,
    ) : Cmd

    /** Ring the terminal. */
    public data class Notify(
        public val title: String,
        public val body: String,
    ) : Cmd

    /** Keep [value] at the config [key] in the user's file, as `cox config set` does: a `/theme` choice. */
    public data class PersistConfig(
        public val key: String,
        public val value: String,
    ) : Cmd

    /** OSC 22: the mouse pointer's shape; asked for only where the terminal draws it, and only on a change. */
    public data class Pointer(
        public val pointer: cox.render.Pointer,
    ) : Cmd

    /** A call into a plugin; the answer comes back as [Msg.Plugin]. */
    public data class Plugin(
        public val request: PluginRequest,
    ) : Cmd

    /** The grant dialog's yes, stored as `cox plugin enable` stores it; the plugin loads next session. */
    public data class PluginGrant(
        public val decision: GrantDecision,
    ) : Cmd

    /** `/plugin new`, `update`, `remove` or `list`, answered with [Msg.PluginMgmt]. */
    public data class PluginMgmt(
        public val request: PluginMgmtRequest,
    ) : Cmd
}

/** What the UI asks the runtime to fetch off-screen; the answer comes back as a [Msg]. The core never sees it. */
public sealed interface Ask {
    /** `git diff HEAD`, answered with [Msg.Diff]. */
    public data object GitDiff : Ask

    /**
     * `[tui.status_line]`: the command's stdin JSON and the terminal width, asked only when either changed; the
     * runtime debounces and answers [Msg.StatusLine].
     */
    public data class StatusLine(
        public val input: JsonObject,
        public val columns: Int,
    ) : Ask

    /** A sibling session's rollout for `/agents`, answered with [Msg.Rollout]. */
    public data class Rollout(
        public val session: SessionId,
    ) : Ask

    /**
     * The theme editor's save: `<themes>/<stem>.toml` with each `(token, colour)` set in the [dark] or light half.
     * The runtime checks [stem], since it is all that keeps the write inside the themes folder, and answers
     * [Msg.ThemeSaved] or a notice.
     */
    public data class SaveTheme(
        public val stem: String,
        public val dark: Boolean,
        public val tokens: List<Pair<String, String>>,
    ) : Ask
}
