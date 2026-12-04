package cox.tui

import cox.protocol.Level
import cox.protocol.SessionId
import cox.render.Line
import cox.render.Style
import cox.sanitize.sanitize

/** What a sibling session is doing, as the other sessions see it. */
public enum class PresenceStatus {
    /** A turn is running. */
    ACTIVE,

    /** Parked on an approval its user has not answered. */
    WAITING,

    /** Between turns. */
    IDLE,

    /** No heartbeat for a while: the process probably died mid-work. */
    STOPPED,
}

/** Another cox session of this project on this machine, as `/agents` lists it. */
public data class Presence(
    public val session: SessionId,
    public val status: PresenceStatus,
)

/**
 * `/agents`: one row per sibling session, then one per background task this session started. A row is name, preset,
 * tier, cost, elapsed and state; a sibling carries none of preset, tier, cost or elapsed, and a task's cost is known
 * only once it finishes, so those show `-`. Each row is paired with the session `Enter` fetches a rollout for, `null`
 * for a task, which has no resumable id.
 */
internal fun agentRows(state: State): List<Pair<String, SessionId?>> {
    val siblings =
        state.presence.map {
            sanitize("${it.session} · preset - · tier - · cost - · elapsed - · ${it.status.name.lowercase()}") to
                it.session
        }
    val tasks =
        state.tasks.map { task ->
            val preset = if (": " in task.label) task.label.substringBefore(": ") else "-"
            val elapsed = (state.tick - task.started).coerceAtLeast(0)
            val tier = task.tier.name.lowercase()
            val seconds = "${elapsed / TICKS_PER_SECOND}.${elapsed % TICKS_PER_SECOND}s"
            sanitize("${task.label} · preset $preset · tier $tier · cost - · elapsed $seconds · running") to null
        }
    return siblings + tasks
}

/** Opens the `/agents` overlay, or says there is nothing to list. */
internal fun openAgents(state: State): List<Cmd> {
    val rows = agentRows(state)
    if (rows.isEmpty()) return said(state, Level.INFO, "no live agents")
    state.modal = Modal.Agents(rows.map { it.first }, rows.map { it.second })
    return emptyList()
}

/** `Up` and `Down` move; `Enter` on a sibling's row asks for its rollout and keeps the list until it arrives. */
internal fun agentsKey(
    state: State,
    open: Modal.Agents,
    key: Key,
): List<Cmd> {
    if (key.code == KeyCode.Named.Esc) return emptyList()
    val last = (open.rows.size - 1).coerceAtLeast(0)
    state.modal =
        when (key.code) {
            KeyCode.Named.Up -> open.copy(selected = (open.selected - 1).coerceAtLeast(0))
            KeyCode.Named.Down -> open.copy(selected = (open.selected + 1).coerceAtMost(last))
            else -> open
        }
    val ask = open.ids.getOrNull(open.selected)?.takeIf { key.code == KeyCode.Named.Enter }
    return listOfNotNull(ask?.let { Cmd.Fetch(Ask.Rollout(it)) })
}

/**
 * The rollout overlay's keys: `Esc` or `?` closes, the page keys scroll. The scroll has no upper bound here, since the
 * cells wrap at a width only the view knows; the view clamps it.
 */
internal fun transcriptKey(
    state: State,
    open: Modal.Transcript,
    key: Key,
): List<Cmd> {
    if (key.code == KeyCode.Named.Esc || key.char == "?") return emptyList()
    state.modal =
        when (key.code) {
            KeyCode.Named.PageDown -> open.copy(scroll = open.scroll + PAGE_LINES)
            KeyCode.Named.PageUp -> open.copy(scroll = (open.scroll - PAGE_LINES).coerceAtLeast(0))
            else -> open
        }
    return emptyList()
}

/**
 * `/agents`' rows over the transcript, the selected one marked as a picker marks its own. The rows went through
 * [sanitize] when the list opened.
 */
public fun agentsLines(
    state: State,
    open: Modal.Agents,
): List<Line> =
    open.rows.mapIndexed { i, row ->
        if (i == open.selected) {
            Line.styled(" ${state.glyphs.cursor} $row", Style(fg = state.theme.selection))
        } else {
            Line.raw("   $row")
        }
    }

/**
 * The status line's count of sibling sessions, only when there are any so a lone session's row is unchanged; `!` when
 * one of them waits for its user.
 */
internal fun agentsSegment(state: State): String {
    val n = state.presence.size
    if (n == 0) return ""
    val plural = if (n == 1) "" else "s"
    val bang = if (state.presence.any { it.status == PresenceStatus.WAITING }) "!" else ""
    return " ${state.glyphs.sep} $n agent$plural$bang"
}

/** The runtime's lists and answers for `/agents`: the sibling sessions, and a rollout to show read-only. */
internal fun onAgentsMsg(
    state: State,
    msg: Msg,
) {
    when (msg) {
        is Msg.Agents -> {
            state.presence = msg.sessions
        }

        is Msg.Rollout -> {
            state.modal = Modal.Transcript(Replay.cells(msg.events, state.columns))
        }

        else -> {}
    }
}
