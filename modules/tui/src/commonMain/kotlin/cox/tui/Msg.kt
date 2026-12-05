package cox.tui

import cox.protocol.Event
import cox.protocol.Presence
import cox.render.ThemeFile

/** Everything [update] folds: keys, the session's events, ticks, and what the runtime fetched off-screen. */
public sealed interface Msg {
    public data class Press(
        public val key: Key,
    ) : Msg

    public data class Paste(
        public val text: String,
    ) : Msg

    public data class Session(
        public val event: Event,
    ) : Msg

    /** The 100 ms clock spinners, elapsed times and `/loop` read. */
    public data object Tick : Msg

    public data class Resize(
        public val width: Int,
        public val height: Int,
    ) : Msg

    /** The terminal gained or lost focus. */
    public data class Focus(
        public val focused: Boolean,
    ) : Msg

    /** One wheel tick; [up] scrolls back. */
    public data class Wheel(
        public val up: Boolean,
    ) : Msg

    /** The working tree's branch and counts, polled by the runtime; `null` outside a repository. */
    public data class Git(
        public val status: GitStatus?,
    ) : Msg

    /** The runtime's answer to [Ask.GitDiff]; `null` outside a repository. */
    public data class Diff(
        public val text: String?,
    ) : Msg

    /** The status command's first line, `null` when it failed or printed nothing; answers [Ask.StatusLine]. */
    public data class StatusLine(
        public val line: String?,
    ) : Msg

    /** The other cox sessions on this machine, as the runtime last listed them. */
    public data class Agents(
        public val sessions: List<Presence>,
    ) : Msg

    /** A sibling session's rollout; answers [Ask.Rollout]. */
    public data class Rollout(
        public val events: List<Event>,
    ) : Msg

    /** The theme editor's file was written as [stem]; answers [Ask.SaveTheme]. A failed save is a notice instead. */
    public data class ThemeSaved(
        public val stem: String,
        public val file: ThemeFile,
    ) : Msg

    /** The mouse moved onto [row] of the live region. */
    public data class Hover(
        public val row: Int,
    ) : Msg

    /** A left click on [row] of the live region. */
    public data class Click(
        public val row: Int,
    ) : Msg

    /** What a plugin declared, rendered or answered. */
    public data class Plugin(
        public val msg: PluginMsg,
    ) : Msg

    /** Plugins that wait for the user's approval, asked one at a time; answered with [Cmd.PluginGrant]. */
    public data class PluginGrants(
        public val dialogs: List<PluginGrantDialog>,
    ) : Msg

    /** The answer to [Cmd.PluginMgmt]: what it printed, or why it [failed]. */
    public data class PluginMgmt(
        public val text: String,
        public val failed: Boolean = false,
    ) : Msg
}
