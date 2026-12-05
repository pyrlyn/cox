package cox.tui

import cox.protocol.Level
import cox.protocol.Mode
import cox.protocol.PermissionMode
import cox.protocol.Submission
import cox.protocol.Tier

/** A key for the composer, and what its edit means for the session. */
internal fun compose(
    state: State,
    key: Key,
): List<Cmd> =
    when (val edit = state.composer.key(key, state.status.busy)) {
        is ComposerEdit.Submit -> submit(state, edit.text)

        is ComposerEdit.SendNow -> sendNow(state, edit.text)

        ComposerEdit.OpenFiles -> open(state, Picker(PickerKind.Files, atCandidates(state)))

        ComposerEdit.OpenCommands -> open(state, Picker(PickerKind.Commands, state.commands))

        // Newest first, the entry wanted is usually the last one; other sessions' prompts follow this one's.
        ComposerEdit.OpenHistory -> open(state, Picker(PickerKind.History, history(state)))

        ComposerEdit.Nothing -> emptyList()
    }

/**
 * A submitted line: `@name task` dispatches a subagent, a slash command or a `!` line acts at once (`/clear` must
 * reach the queue it empties), and plain text is a turn, or queued behind the running one.
 */
private fun submit(
    state: State,
    text: String,
): List<Cmd> {
    val agent = agentLine(state.agentNames, text)
    val action =
        if (agent ==
            null
        ) {
            pluginCommand(state, text) ?: SlashCommands.parse(text, state.status.tier ?: Tier.CODE, state.fileCommands)
        } else {
            null
        }
    return when {
        agent != null -> userAgent(state, agent.first, agent.second)
        action != null -> act(state, action)
        state.status.busy -> emptyList<Cmd>().also { state.queue.addLast(text) }
        else -> listOf(Cmd.Submit(userTurn(state, text)))
    }
}

/**
 * `Ctrl+Enter` or `Alt+Enter` while a turn runs: the text joins the queue's tail, so the interrupt this asks for,
 * once acknowledged, sends everything typed so far as one turn.
 */
private fun sendNow(
    state: State,
    text: String,
): List<Cmd> {
    if (text.isNotBlank()) state.queue.addLast(text)
    state.sendNow = true
    return listOf(Cmd.Submit(Submission.Interrupt))
}

/** `@name task` at the line start with a name it dispatches and a task; an `@file` mention is a normal turn. */
private fun agentLine(
    names: List<String>,
    text: String,
): Pair<String, String>? {
    val rest = text.removePrefix("@").takeIf { text.startsWith('@') } ?: return null
    val name = rest.substringBefore(' ', missingDelimiterValue = "")
    val task = rest.substringAfter(' ', missingDelimiterValue = "").trim()
    return (name to task).takeIf { name in names && task.isNotEmpty() }
}

/** `@name task`; refused mid-turn here, as `!` is, since the core would refuse it anyway. */
private fun userAgent(
    state: State,
    name: String,
    task: String,
): List<Cmd> {
    if (!state.status.busy) return listOf(Cmd.Submit(Submission.UserAgent(name, task)))
    notice(state, Level.WARN, "a turn is running; `@$name` waits until it ends")
    return emptyList()
}

/**
 * A user turn from any source. In architect it carries the think consent given once for the stretch; anywhere else
 * that flag would move the turn to think, so it stays off.
 */
internal fun userTurn(
    state: State,
    text: String,
): Submission = Submission.UserTurn(text, emptyList(), state.sessionMode == Mode.ARCHITECT && state.thinkConfirmed)

internal fun setMode(
    state: State,
    mode: PermissionMode,
): List<Cmd> {
    state.mode = mode
    return listOf(Cmd.Submit(Submission.SetPermissionMode(mode)))
}

private fun open(
    state: State,
    picker: Picker,
): List<Cmd> {
    state.modal = Modal.Choose(picker)
    return emptyList()
}

private fun history(state: State): List<String> = state.composer.history.reversed() + state.pastPrompts.map { it.first }
