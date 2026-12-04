package cox.tui

import cox.protocol.Event
import cox.sanitize.sanitize

/** Background tasks: started, finished, and the messages sent to and from them. */
internal fun onTask(
    state: State,
    event: Event,
): List<Cmd>? {
    when (event) {
        is Event.TaskCreated -> state.tasks += TaskRow(event.task, event.label, event.tier, state.tick)
        is Event.TaskCompleted -> completed(state, event)
        is Event.TaskMessage -> message(state, event)
        else -> return null
    }
    return emptyList()
}

private fun completed(
    state: State,
    event: Event.TaskCompleted,
) {
    val at = state.tasks.indexOfFirst { it.id == event.task }
    if (at < 0) return
    val row = state.tasks.removeAt(at)
    state.finishedTasks += Tasks.finishedLine(event.task, row.label, event.exitCode, event.archive)
    val over = state.finishedTasks.size - Tasks.FINISHED_KEPT
    if (over > 0) state.finishedTasks.subList(0, over).clear()
}

/**
 * [Event.TaskMessage.task] is always the task the message concerns, the addressee or the speaker; its label is
 * looked up now, since a finished task is gone from the list by the time a late reply draws. Both ends of the text
 * are model-written, so it is sanitized here, once.
 */
private fun message(
    state: State,
    event: Event.TaskMessage,
) {
    val at = state.tasks.indexOfFirst { it.id == event.task }
    val label = sanitize(state.tasks.getOrNull(at)?.label ?: event.task.toString())
    val text = sanitize(event.text)
    if (at >= 0) state.tasks[at] = state.tasks[at].copy(lastMessage = text.lineSequence().firstOrNull().orEmpty())
    state.transcript += Cell.TaskMessage(label, text, event.from == event.task)
}
