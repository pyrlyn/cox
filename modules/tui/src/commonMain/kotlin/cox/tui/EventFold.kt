package cox.tui

import cox.protocol.Event

/**
 * The session's events folded into the state. A security notice becomes the banner rather than a cell; every other
 * event goes to the handler of its concern. The archive's `Advised` has no cox event: the `TurnStarted` after it
 * already carries the tier and model it advised.
 */
internal fun onEvent(
    state: State,
    event: Event,
): List<Cmd> {
    val banner = Banner.of(event)
    if (banner != null) {
        state.banner = banner
        return emptyList()
    }
    return onItem(state, event)
        ?: onTool(state, event)
        ?: onTurn(state, event)
        ?: onSessionState(state, event)
        ?: onTask(state, event)
        ?: onOther(state, event)
}

/** Notices and errors are cells; the rest changes nothing the UI shows. */
private fun onOther(
    state: State,
    event: Event,
): List<Cmd> {
    when (event) {
        is Event.Notice -> {
            state.transcript += Cell.Notice(event.level, event.text)
        }

        is Event.Error -> {
            state.transcript += Cell.Error(event.error.describe(), event.fatal)
        }

        else -> {}
    }
    return emptyList()
}
