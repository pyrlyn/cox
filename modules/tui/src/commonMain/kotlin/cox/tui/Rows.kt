package cox.tui

import cox.protocol.TaskId
import cox.protocol.Tier

/** One user turn as the rewind timeline shows it; [cellAt] is where its user cell sits, so a rewind cuts there. */
public data class TurnRow(
    public val seq: Int,
    public val text: String,
    public val files: Int,
    public val cellAt: Int,
)

/**
 * A running background task: [started] is the tick at `TaskCreated`, [lastMessage] the sanitized first line of the
 * last message naming it.
 */
public data class TaskRow(
    public val id: TaskId,
    public val label: String,
    public val tier: Tier,
    public val started: Long,
    public val lastMessage: String? = null,
)

/** `/loop`'s running state, in ticks so a replayed tick stream behaves as a real one. */
public data class Loop(
    public val prompt: String,
    public val intervalTicks: Long,
    public val nextAt: Long,
    /** The loop's own cap; the session's still applies underneath. */
    public val budgetUsd: Double,
    /** The session's spend when the loop started, so the cap counts only the loop's own. */
    public val startedCostUsd: Double,
    public val iterations: Int = 0,
)

/** `tui.notify`: when a finished turn, an approval or a question rings the terminal. */
public enum class Notify {
    /** Only while the terminal is unfocused. */
    AUTO,
    ALWAYS,
    OFF,
    ;

    public companion object {
        /** An unknown value is [AUTO]. */
        public fun parse(text: String): Notify =
            when (text) {
                "always" -> ALWAYS
                "off" -> OFF
                else -> AUTO
            }
    }
}

/** `[tui.status_line]`: whether the user's command runs, the last input it was asked with, and its last line. */
public data class StatusScript(
    public val enabled: Boolean,
    public val lastInput: Pair<String, Int>? = null,
    public val line: String? = null,
)
