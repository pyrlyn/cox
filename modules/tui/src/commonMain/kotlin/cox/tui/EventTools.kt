package cox.tui

import cox.protocol.CallId
import cox.protocol.Event
import cox.protocol.TodoItem
import cox.protocol.ToolResult
import cox.protocol.todoList

/** Tool calls: the cards, their streamed output and results, and the approvals and questions they wait on. */
internal fun onTool(
    state: State,
    event: Event,
): List<Cmd>? =
    when (event) {
        is Event.ToolCallRequested -> {
            requested(state, event)
        }

        is Event.ToolCallOutput -> {
            emptyList<Cmd>().also {
                changeTool(state, event.callId) {
                    it.copy(
                        output =
                            it.output + event.delta,
                    )
                }
            }
        }

        is Event.ToolCallDone -> {
            done(state, event.callId, event.result)
        }

        is Event.ApprovalRequired -> {
            ask(state, Modal.Approval(event.call, event.why, event.source?.agent))
            notify(state, "approval: ${event.call.name} ${event.call.subject}")
        }

        is Event.ApprovalDecided -> {
            emptyList<Cmd>().also { approvalDecided(state, event.callId) }
        }

        is Event.QuestionAsked -> {
            ask(state, Modal.Question(event.callId, event.question, event.options, event.source?.agent))
            notify(state, "question: ${event.question}")
        }

        else -> {
            null
        }
    }

/** A `!` line's call is the next `bash` one, and the UI stays busy until it is done. */
private fun requested(
    state: State,
    event: Event.ToolCallRequested,
): List<Cmd> {
    val call = event.call
    val user = call.name == "bash" && state.shell != null
    if (user) {
        state.shell = null
        state.shellCall = call.id
        state.status.busy = true
    }
    state.transcript += Cell.Tool(call, started = state.tick, user = user)
    return emptyList()
}

/**
 * A result closes its card, and the `todo` tool's list becomes the panel's. A `!` line has no turn end: its card
 * closing ends it, and a message queued behind it goes out as a turn's end would send it.
 */
private fun done(
    state: State,
    id: CallId,
    result: ToolResult,
): List<Cmd> {
    changeTool(state, id) { card ->
        if (card.call.name == "todo" && result.ok) result.todoList()?.let { planned(state, it) }
        card.copy(result = result)
    }
    if (state.shellCall != id) return emptyList()
    state.shellCall = null
    state.status.busy = false
    return listOfNotNull(state.queue.removeFirstOrNull()?.let { Cmd.Submit(userTurn(state, it)) })
}

private fun planned(
    state: State,
    list: List<TodoItem>,
) {
    state.todo = list
    state.todoLog += state.currentSeq to list
}

private fun changeTool(
    state: State,
    id: CallId,
    change: (Cell.Tool) -> Cell.Tool,
) {
    val at = state.transcript.indexOfLast { (it as? Cell.Tool)?.call?.id == id }
    if (at >= 0) state.transcript[at] = change(state.transcript[at] as Cell.Tool)
}
