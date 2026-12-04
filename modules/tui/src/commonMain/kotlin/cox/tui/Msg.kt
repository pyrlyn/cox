package cox.tui

import cox.protocol.Event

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
}
