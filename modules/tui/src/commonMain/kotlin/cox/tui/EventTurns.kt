package cox.tui

import cox.protocol.Event
import cox.protocol.StopReason

/** Turns: their start and end, what they cost and how full the context is, checkpoints and rewinds. */
internal fun onTurn(
    state: State,
    event: Event,
): List<Cmd>? =
    when (event) {
        is Event.TurnStarted -> {
            emptyList<Cmd>().also { started(state, event) }
        }

        is Event.TurnDone -> {
            turnDone(state, event.stop)
        }

        is Event.Rewound -> {
            emptyList<Cmd>().also { if (event.conversation) cut(state, event.toTurn) }
        }

        else -> {
            measured(state, event)
        }
    }

/**
 * Only the part of [event] the status row shows, as the fold above takes it: a surface that keeps no cells follows the
 * row through this, so its model, cost, context, effort and title read as the terminal UI's.
 */
internal fun statusOnly(
    state: State,
    event: Event,
) {
    when (event) {
        is Event.TurnStarted -> started(state, event)
        is Event.TurnDone -> state.status.busy = false
        is Event.StateChanged, is Event.TitleSet -> onSessionState(state, event)
        else -> measured(state, event)
    }
}

/** What a turn reports about itself: its cost, its model, how full the context is, the files it changed. */
private fun measured(
    state: State,
    event: Event,
): List<Cmd>? =
    when (event) {
        is Event.Usage -> {
            emptyList<Cmd>().also { usage(state.status, event.usage) }
        }

        is Event.ModelSwitched -> {
            emptyList<Cmd>().also {
                if (state.status.tier == event.tier) state.status.model = event.to.value
            }
        }

        is Event.ContextBreakdown -> {
            emptyList<Cmd>().also {
                event.breakdown.window
                    ?.takeIf { it > 0 }
                    ?.let { state.status.contextWindow = it }
                state.status.context = event.breakdown
            }
        }

        is Event.Checkpoint -> {
            emptyList<Cmd>().also {
                state.turns.removeLastOrNull()?.let { state.turns += it.copy(files = it.files + event.files.size) }
            }
        }

        else -> {
            null
        }
    }

private fun started(
    state: State,
    event: Event.TurnStarted,
) {
    state.currentSeq = event.seq
    state.status.busy = true
    // A `!` the core refused never got its card.
    state.shell = null
    state.status.tier = event.tier
    state.status.model = event.model.value
}

private fun usage(
    status: Status,
    usage: cox.protocol.Usage,
) {
    status.costUsd += usage.costUsd
    status.contextTokens = usage.contextTokens()
    status.cacheRatio = usage.cacheRatio()
}

/** An interrupt is the user's own doing, so only another end rings; then the queue moves on. */
private fun turnDone(
    state: State,
    stop: StopReason,
): List<Cmd> {
    state.status.busy = false
    val rang = if (stop == StopReason.Interrupted) emptyList() else notify(state, "turn done")
    return rang + queued(state, stop)
}

/**
 * A natural end sends the queue's head as the next turn; the interrupt send-now asked for joins everything queued
 * into one turn instead. A plain interrupt leaves the queue alone: the user cancelled, they did not ask to send.
 */
private fun queued(
    state: State,
    stop: StopReason,
): List<Cmd> {
    val text =
        when {
            stop != StopReason.Interrupted -> {
                state.queue.removeFirstOrNull()
            }

            state.sendNow -> {
                state.sendNow = false
                state.queue
                    .joinToString("\n\n")
                    .also { state.queue.clear() }
                    .takeIf { it.isNotEmpty() }
            }

            else -> {
                null
            }
        }
    return listOfNotNull(text?.let { Cmd.Submit(userTurn(state, it)) })
}

/**
 * A conversation rewind cuts the transcript where the first rewound turn's user cell sits. The plan goes back with it:
 * the model no longer knows the list a rewound turn wrote, so the panel must not show it either.
 */
private fun cut(
    state: State,
    toTurn: Int,
) {
    state.todoLog.removeAll { (seq, _) -> seq >= toTurn }
    state.todo =
        state.todoLog
            .lastOrNull()
            ?.second
            .orEmpty()
    val at = state.turns.indexOfFirst { it.seq >= toTurn }
    if (at < 0) return
    val cell = state.turns[at].cellAt.coerceAtMost(state.transcript.size)
    state.transcript.subList(cell, state.transcript.size).clear()
    state.turns.subList(at, state.turns.size).clear()
}
