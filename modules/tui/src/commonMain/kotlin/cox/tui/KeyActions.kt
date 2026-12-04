package cox.tui

import cox.protocol.CallId
import cox.protocol.PermissionMode
import cox.protocol.Submission

// The view toggles and quit act over an open modal too; every other action waits for it to close.
private val GLOBAL = setOf(KeyAction.Quit, KeyAction.Thinking, KeyAction.Transcript, KeyAction.Expand)

/**
 * A keymap action; `null` leaves the key to the modal or the composer. A binding on a plain character acts only on
 * an empty composer, so typing "yes" still types it.
 */
internal fun runAction(
    state: State,
    action: KeyAction,
    key: Key,
): List<Cmd>? {
    val plain = key.code is KeyCode.Char && !key.ctrl && !key.alt
    val waits = (plain && !state.composer.isEmpty) || (state.modal != null && action !in GLOBAL)
    return if (waits) null else viewAction(state, action) ?: copyAction(state, action) ?: turnAction(state, action, key)
}

/** The actions that change what the screen shows. */
private fun viewAction(
    state: State,
    action: KeyAction,
): List<Cmd>? =
    when (action) {
        KeyAction.Quit -> listOf(Cmd.Quit)
        KeyAction.Thinking -> emptyList<Cmd>().also { state.showThinking = !state.showThinking }
        KeyAction.Transcript -> emptyList<Cmd>().also { state.showDiffs = !state.showDiffs }
        KeyAction.Expand -> expandLast(state)
        KeyAction.Diff -> listOf(Cmd.Fetch(Ask.GitDiff))
        KeyAction.Help -> emptyList<Cmd>().also { state.modal = Modal.Help }
        else -> null
    }

/** The actions that act on the turn: the composer's own keys, the mode, interrupting and backgrounding. */
private fun turnAction(
    state: State,
    action: KeyAction,
    key: Key,
): List<Cmd>? =
    when (action) {
        KeyAction.Send -> compose(state, Key.of(KeyCode.Named.Enter))

        KeyAction.Newline -> compose(state, Key.of(KeyCode.Named.Enter, Modifier.Shift))

        KeyAction.SendNow -> compose(state, Key.of(KeyCode.Named.Enter, Modifier.Alt))

        KeyAction.ModeCycle -> setMode(state, nextMode(state.mode))

        KeyAction.Interrupt -> interrupt(state, key)

        // The newest pending `bash` or `agent` card becomes a background task.
        KeyAction.Background -> detachableCall(state)?.let { listOf(Cmd.Submit(Submission.Background(it))) }

        KeyAction.Unqueue -> unqueue(state)

        else -> null
    }

/** `Shift+Tab`'s cycle: default, plan, auto, and round again; bypass is only ever asked for by name. */
internal fun nextMode(mode: PermissionMode): PermissionMode =
    when (mode) {
        PermissionMode.DEFAULT -> PermissionMode.PLAN
        PermissionMode.PLAN -> PermissionMode.AUTO
        PermissionMode.AUTO, PermissionMode.BYPASS -> PermissionMode.DEFAULT
    }

/** In vim's normal and visual modes `Esc` only cancels a pending command; `Ctrl+C` still interrupts. */
private fun interrupt(
    state: State,
    key: Key,
): List<Cmd>? {
    val vimOwnsEsc = state.composer.vimMode.let { it != null && it != VimMode.Insert }
    return if (key.code == KeyCode.Named.Esc && vimOwnsEsc) null else listOf(Cmd.Submit(Submission.Interrupt))
}

/** The queue's tail back for editing; a composer with text keeps the key for its own line-kill. */
private fun unqueue(state: State): List<Cmd>? {
    if (!state.composer.isEmpty) return null
    state.queue.removeLastOrNull()?.let { state.composer.setText(it) }
    return emptyList()
}

/** `Ctrl+E`: the last tool card's output opened past its fold, or folded again. */
private fun expandLast(state: State): List<Cmd> {
    val last = state.transcript.indexOfLast { it is Cell.Tool }
    if (last >= 0 && !state.expanded.remove(last)) state.expanded += last
    return emptyList()
}

private fun detachableCall(state: State): CallId? =
    state.transcript
        .lastOrNull { it is Cell.Tool && it.result == null && it.call.name in DETACHABLE }
        ?.let { (it as Cell.Tool).call.id }

private val DETACHABLE = setOf("bash", "agent")
