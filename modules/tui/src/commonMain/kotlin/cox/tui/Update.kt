package cox.tui

import cox.sanitize.sanitize

/** Lines a `PageUp` or `PageDown` moves an overlay: the region is 15 rows, so a page is a little less. */
internal const val PAGE_LINES: Int = 10

/** Lines one wheel tick moves: a nudge, not a page. */
internal const val WHEEL_LINES: Int = 3

/**
 * Folds [msg] into [state] and returns what the runtime must do: the step itself, then the tab progress and the
 * status command's input, which follow whatever the step changed.
 */
public fun update(
    state: State,
    msg: Msg,
): List<Cmd> = step(state, msg) + listOfNotNull(progress(state), scriptAsk(state))

private fun step(
    state: State,
    msg: Msg,
): List<Cmd> =
    when (msg) {
        is Msg.Press -> onKey(state, msg.key)
        is Msg.Session -> onEvent(state, msg.event) + ItemRenders.afterEvent(state, msg.event)
        Msg.Tick -> tick(state).also { ItemRenders.expire(state) }
        is Msg.Plugin -> onPlugin(state, msg.msg)
        is Msg.PluginGrants, is Msg.PluginMgmt -> onPluginMgmt(state, msg)
        is Msg.Hover -> hover(state, msg.row)
        is Msg.Click -> click(state, msg.row)
        else -> onOutside(state, msg)
    }

/** What arrives from outside the keys and the session: the terminal, the clock and the runtime's answers. */
private fun onOutside(
    state: State,
    msg: Msg,
): List<Cmd> {
    when (msg) {
        is Msg.Paste -> {
            state.composer.insert(msg.text)
        }

        // A resize changes the area every visible plugin slot was rendered for.
        is Msg.Resize -> {
            state.term = msg.width to msg.height
            return renderRequests(state)
        }

        is Msg.Focus -> {
            state.focused = msg.focused
        }

        is Msg.Wheel -> {
            wheel(state, msg.up)
        }

        is Msg.Git -> {
            state.git = msg.status
        }

        // git's output is a tool's, so it is sanitized once, here at the boundary.
        is Msg.Diff -> {
            state.modal = Modal.Diff(sanitize(msg.text.orEmpty()))
        }

        is Msg.StatusLine -> {
            state.statusScript = state.statusScript?.copy(line = msg.line)
        }

        is Msg.Agents, is Msg.Rollout -> {
            onAgentsMsg(state, msg)
        }

        is Msg.ThemeSaved -> {
            onThemeSaved(state, msg)
        }

        else -> {}
    }
    return emptyList()
}

/** The tab's progress follows what the state now shows, sent only on a change and only where it is drawn. */
private fun progress(state: State): Cmd? {
    val waiting = state.modal is Modal.Approval || state.modal is Modal.Question
    val want =
        when {
            !state.status.busy -> Progress.Idle
            waiting -> Progress.Paused
            else -> Progress.Busy
        }
    if (!state.caps.osc94 || want == state.progress) return null
    state.progress = want
    return Cmd.ShowProgress(want)
}

/** A wheel tick scrolls the overlay in front, or the transcript when there is none. */
private fun wheel(
    state: State,
    up: Boolean,
) {
    val step = if (up) WHEEL_LINES else -WHEEL_LINES
    when (val open = state.modal) {
        is Modal.Diff -> {
            state.modal = open.scrolledBy(-step)
        }

        null -> {
            state.scroll = (state.scroll + step).coerceAtLeast(0)
        }

        else -> {}
    }
}

/** Rings the terminal when `tui.notify` says this moment should. */
internal fun notify(
    state: State,
    body: String,
): List<Cmd> {
    val ring =
        when (state.notify) {
            Notify.ALWAYS -> true
            Notify.AUTO -> !state.focused
            Notify.OFF -> false
        }
    return if (ring) listOf(Cmd.Notify(NOTIFY_TITLE, body)) else emptyList()
}

private const val NOTIFY_TITLE = "cox"
