package cox.tui

import cox.protocol.CallId

// The one modal slot and the approvals and questions that wait for it. Several can be pending at once (parallel tool
// calls, a subagent's relayed prompt, an MCP server's elicitation); the archive put each new one in the slot over the
// last, so the earlier call waited for an answer nobody could give any more.

/** An approval or a question: a call waits until the user answers it. */
internal val Modal.asksUser: Boolean get() = this is Modal.Approval || this is Modal.Question

/** Opens [modal], or queues it behind an approval or question already open; anything else in the slot gives way. */
internal fun ask(
    state: State,
    modal: Modal,
) {
    if (state.modal?.asksUser == true) state.waiting += modal else state.modal = modal
}

/** The open prompt was answered: the next waiting one takes the slot. */
internal fun askNext(state: State) {
    state.modal = state.waiting.removeFirstOrNull()
}

/**
 * The session decided [call] itself (an interrupt, a rule, another surface) or confirmed the user's answer: its
 * prompt goes, open or waiting, and nothing else does.
 */
internal fun approvalDecided(
    state: State,
    call: CallId,
) {
    val open = state.modal
    if (open is Modal.Approval && open.call.id == call) {
        askNext(state)
    } else {
        state.waiting.removeAll { it is Modal.Approval && it.call.id == call }
    }
}
