package cox.tui

import cox.protocol.Level
import cox.protocol.Submission
import cox.protocol.formatUsd

/** What a slash command or a `!` line does. */
internal fun act(
    state: State,
    action: CommandAction,
): List<Cmd> =
    when (action) {
        is CommandAction.Submit -> {
            submitted(state, action.submission)
        }

        is CommandAction.Screen -> {
            screen(state, action)
        }

        is CommandAction.Notice -> {
            said(state, Level.WARN, action.text)
        }

        is CommandAction.Mode -> {
            setMode(state, action.mode)
        }

        is CommandAction.Shell -> {
            shell(state, action)
        }

        is CommandAction.LoopStart -> {
            loopStart(state, action)
        }

        is CommandAction.Fork, is CommandAction.Handoff -> {
            leave(state, action)
        }

        is CommandAction.Theme -> {
            theme(state, action.name)
        }

        // `/refine` is K8's: it says so rather than vanish.

        is CommandAction.Refine -> {
            said(state, Level.WARN, "refine: not built yet")
        }

        is CommandAction.PluginCommand -> {
            listOf(Cmd.Plugin(PluginRequest.Command(action.plugin, action.name, action.args)))
        }

        is CommandAction.PluginNew, is CommandAction.PluginUpdate, is CommandAction.PluginList,
        is CommandAction.PluginRemove,
        -> {
            manage(state, action)
        }
    }

/** `/plugin`'s management: everything but removal goes straight to the runtime, which runs `cox plugin`'s code. */
private fun manage(
    state: State,
    action: CommandAction,
): List<Cmd> =
    when (action) {
        is CommandAction.PluginNew -> {
            pluginNew(state, action)
        }

        // The terminal has no line to prompt a widened list on, so the runtime pre-approves an update as `--yes` would.
        is CommandAction.PluginUpdate -> {
            listOf(Cmd.PluginMgmt(PluginMgmtRequest.Update(action.ids, action.all, action.check, action.rollback)))
        }

        is CommandAction.PluginList -> {
            listOf(Cmd.PluginMgmt(PluginMgmtRequest.Listing(action.json)))
        }

        // The one irreversible plugin action: only the confirmation's `y` sends it.
        is CommandAction.PluginRemove -> {
            emptyList<Cmd>().also { state.modal = Modal.PluginRemove(action.id, action.keepData) }
        }

        else -> {
            emptyList()
        }
    }

/** The languages `/plugin new` scaffolds, in the picker's order. */
internal val PLUGIN_LANGS: List<String> = listOf("rust", "go", "kotlin", "dart")

/** With `--lang` the runtime checks it and writes the package; without, the picker asks first. */
private fun pluginNew(
    state: State,
    action: CommandAction.PluginNew,
): List<Cmd> {
    val lang = action.lang
    if (lang != null) return listOf(Cmd.PluginMgmt(PluginMgmtRequest.New(action.name, lang, action.with)))
    state.pendingPluginNew = action.name to action.with
    state.modal = Modal.Choose(Picker(PickerKind.PluginLang, PLUGIN_LANGS))
    return emptyList()
}

/** `/clear` leaves for a fresh session, taking neither the queue nor an old loop's prompt with it. */
private fun submitted(
    state: State,
    submission: Submission,
): List<Cmd> {
    if (submission is Submission.SetEffort) state.status.effort = submission.effort
    val clear = submission is Submission.Command && submission.command.name == "clear"
    if (clear) {
        state.queue.clear()
        state.activeLoop = null
    }
    return listOf(if (clear) Cmd.Clear else Cmd.Submit(submission))
}

/** The core refuses a `!` mid-turn anyway; saying so here keeps the card from latching onto the turn's next call. */
private fun shell(
    state: State,
    action: CommandAction.Shell,
): List<Cmd> {
    if (state.status.busy) return said(state, Level.WARN, "a turn is running; `!` waits until it ends")
    state.shell = action.command
    return listOf(Cmd.Submit(Submission.UserShell(action.command, action.share)))
}

/** The interval is whole seconds, so ticks lose nothing; no `--budget` means the session cap. */
private fun loopStart(
    state: State,
    action: CommandAction.LoopStart,
): List<Cmd> {
    val seconds = action.interval.inWholeSeconds
    val ticks = (seconds * TICKS_PER_SECOND).coerceAtLeast(1)
    val budget = action.budgetUsd ?: state.status.budgetCapUsd
    state.activeLoop = Loop(action.prompt, ticks, state.tick + ticks, budget, state.status.costUsd)
    return said(state, Level.INFO, "loop started: every ${seconds}s, budget \$${formatUsd(budget)}")
}

/** A running turn would be cut mid-write, so `/fork` and `/handoff` wait for it. */
private fun leave(
    state: State,
    action: CommandAction,
): List<Cmd> {
    val fork = action as? CommandAction.Fork
    val turn = fork?.turn
    return when {
        state.status.busy -> {
            said(state, Level.WARN, "interrupt the turn first")
        }

        turn != null && state.turns.none { it.seq == turn } -> {
            said(state, Level.WARN, "fork: no turn T$turn; /rewind lists them")
        }

        else -> {
            state.queue.clear()
            listOf(if (fork != null) Cmd.Fork(turn) else Cmd.Handoff((action as CommandAction.Handoff).objective))
        }
    }
}

internal fun said(
    state: State,
    level: Level,
    text: String,
): List<Cmd> {
    notice(state, level, text)
    return emptyList()
}
