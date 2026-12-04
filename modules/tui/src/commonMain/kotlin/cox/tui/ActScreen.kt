package cox.tui

import cox.protocol.Level
import cox.protocol.Submission
import cox.protocol.formatUsd

/** A command that changes what the screen shows, steps through the turns, or ends the UI. */
internal fun screen(
    state: State,
    action: CommandAction.Screen,
): List<Cmd> = shown(state, action) ?: listed(state, action) ?: stepped(state, action)

private fun shown(
    state: State,
    action: CommandAction.Screen,
): List<Cmd>? =
    when (action) {
        CommandAction.Screen.Quit -> listOf(Cmd.Quit)
        CommandAction.Screen.Context -> emptyList<Cmd>().also { state.modal = Modal.Context }
        CommandAction.Screen.Todo -> emptyList<Cmd>().also { state.showTodo = !state.showTodo }
        CommandAction.Screen.Resume -> resume(state)
        CommandAction.Screen.Vim -> emptyList<Cmd>().also { state.composer.setVim(state.composer.vimMode == null) }
        else -> null
    }

/** The commands that answer with a notice listing something. */
private fun listed(
    state: State,
    action: CommandAction.Screen,
): List<Cmd>? =
    when (action) {
        CommandAction.Screen.Help -> said(state, Level.INFO, CommandText.help(state.keymap))

        CommandAction.Screen.Cost -> said(state, Level.INFO, cost(state.status))

        CommandAction.Screen.Tasks -> said(state, Level.INFO, Tasks.list(state.tasks, state.finishedTasks))

        // Live sessions and subagents come with K8; until then there are none to list.
        CommandAction.Screen.Agents -> said(state, Level.INFO, "no live agents")

        CommandAction.Screen.Sessions -> said(state, Level.INFO, sessions(state))

        else -> null
    }

private fun stepped(
    state: State,
    action: CommandAction.Screen,
): List<Cmd> =
    when (action) {
        CommandAction.Screen.Rewind -> {
            openRewind(state)
        }

        CommandAction.Screen.Undo -> {
            undo(state)
        }

        CommandAction.Screen.Redo -> {
            listOf(Cmd.Submit(Submission.Redo))
        }

        CommandAction.Screen.LoopStop -> {
            loopStop(state)
        }

        // A plugin's manifest is read only when a session opens, so a reload is a fresh session.
        CommandAction.Screen.PluginReload -> {
            state.queue.clear()
            state.activeLoop = null
            notice(state, Level.INFO, "plugin reload: restarting session to reload plugins")
            listOf(Cmd.Clear)
        }

        else -> {
            emptyList()
        }
    }

private fun cost(status: Status): String =
    "\$${formatUsd(status.costUsd)} this session · ${status.contextTokens} tokens in context"

private fun sessions(state: State): String =
    if (state.sessions.isEmpty()) {
        "no sessions for this project yet"
    } else {
        state.sessions.joinToString("\n") { (id, row) -> "$id · $row" }
    }

private fun resume(state: State): List<Cmd> {
    state.modal = Modal.Choose(Picker(PickerKind.Sessions, state.sessions.map { it.second }))
    return emptyList()
}

/** A code-only rewind of the last turn. */
private fun undo(state: State): List<Cmd> {
    val last = state.turns.lastOrNull() ?: return said(state, Level.WARN, "undo: no turn yet")
    return listOf(Cmd.Submit(Submission.Rewind(last.seq, code = true, conversation = false)))
}

private fun loopStop(state: State): List<Cmd> {
    val running = state.activeLoop != null
    state.activeLoop = null
    return if (running) said(state, Level.INFO, "loop stopped") else said(state, Level.WARN, "no loop running")
}
