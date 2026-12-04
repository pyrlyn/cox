package cox.tui

import cox.protocol.Level

/** Ticks in a second: the clock runs at 100 ms. */
internal const val TICKS_PER_SECOND: Long = 10

/** One tick: spinners and elapsed times move, and a due `/loop` fires. */
internal fun tick(state: State): List<Cmd> {
    state.tick += 1
    return loopTick(state)
}

/**
 * `/loop`'s timer. A due loop fires the way an idle Enter does, a direct submit, so a turn still running only makes
 * it wait for a later tick; its own budget is checked first, so a spent loop stops instead of firing once more.
 */
private fun loopTick(state: State): List<Cmd> {
    val loop = state.activeLoop
    val spent = loop != null && state.status.costUsd - loop.startedCostUsd >= loop.budgetUsd
    if (spent) {
        state.activeLoop = null
        notice(state, Level.WARN, "loop stopped: budget reached")
    }
    val due = loop?.takeIf { !spent && !state.status.busy && state.tick >= it.nextAt } ?: return emptyList()
    state.activeLoop = due.copy(nextAt = state.tick + due.intervalTicks, iterations = due.iterations + 1)
    return listOf(Cmd.Submit(userTurn(state, due.prompt)))
}

/** A notice cell from the UI itself. */
internal fun notice(
    state: State,
    level: Level,
    text: String,
) {
    state.transcript += Cell.Notice(level, text)
}
