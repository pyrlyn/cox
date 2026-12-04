package cox.tui

import cox.protocol.CallId
import cox.protocol.Event
import cox.protocol.Level
import cox.protocol.Mode

/** The session's own state: the mode and effort as the core settled them, and its title. */
internal fun onSessionState(
    state: State,
    event: Event,
): List<Cmd>? {
    when (event) {
        // The core's word replaces what a key or a slash command set ahead of it.
        is Event.StateChanged -> {
            state.mode = event.mode
            state.status.effort = event.effort
        }

        is Event.ModeChanged -> {
            state.mode = event.permissionMode
            modeChanged(state, event.mode)
        }

        is Event.TitleSet -> {
            state.title = event.title
        }

        else -> {
            return null
        }
    }
    return emptyList()
}

/**
 * Entering architect asks the think price once per stretch in the question modal; leaving it forgets the answer, so
 * the next stretch asks again. With the slot taken, a notice says how to be asked again.
 */
private fun modeChanged(
    state: State,
    mode: Mode,
) {
    state.sessionMode = mode
    if (mode != Mode.ARCHITECT) {
        state.thinkConfirmed = false
        return
    }
    val asking = (state.modal as? Modal.Question)?.call?.let { it == state.thinkConsent } == true
    when {
        state.thinkConfirmed || asking -> {}

        state.modal == null -> {
            val id = CallId.new()
            state.thinkConsent = id
            state.modal = Modal.Question(id, thinkQuestion(state.thinkPrice), listOf("yes", "no"))
        }

        else -> {
            notice(state, Level.WARN, "architect: think price not confirmed yet; run /mode architect again")
        }
    }
}

private fun thinkQuestion(price: String): String = "architect mode runs main turns on the think tier ($price); use it?"
