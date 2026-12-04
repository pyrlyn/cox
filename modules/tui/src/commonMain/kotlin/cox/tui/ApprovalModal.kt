package cox.tui

import cox.protocol.Decision
import cox.protocol.Submission
import cox.protocol.ToolCall
import cox.protocol.stringOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The bash tool's input field `e` rewrites. */
private const val COMMAND_FIELD = "command"

/** Proposed diff rows shown at once, so a large edit never pushes the composer off the screen. */
internal const val DIFF_ROWS: Int = 12

private const val DENIED = "denied by user"

/**
 * A key for the open approval: `y` or `Enter` allows once, `s` for the session, `n` or `Esc` denies, `e` edits a bash
 * command, which `Enter` sends as [Decision.Edit] and `Esc` leaves. `PageDown` and `PageUp` scroll a long proposed
 * diff. An answer opens the next waiting prompt.
 */
internal fun approvalKey(
    state: State,
    approval: Modal.Approval,
    key: Key,
): List<Cmd> {
    val decision = decision(approval, key)
    if (decision == null) {
        state.modal = undecided(state, approval, key)
        return emptyList()
    }
    askNext(state)
    return listOf(Cmd.Submit(Submission.Approve(approval.call.id, decision)))
}

private fun decision(
    approval: Modal.Approval,
    key: Key,
): Decision? {
    val editing = approval.editing
    val enter = key.code == KeyCode.Named.Enter
    return when {
        editing != null -> if (enter) edited(approval.call, editing) else null
        key.char == "y" || enter -> Decision.Allow
        key.char == "s" -> Decision.AllowForSession
        key.char == "n" || key.code == KeyCode.Named.Esc -> Decision.Deny(DENIED)
        else -> null
    }
}

/** The command unchanged is a plain allow; a changed one replaces the input's `command` and keeps the rest. */
private fun edited(
    call: ToolCall,
    text: String,
): Decision {
    if (text == bashCommand(call)) return Decision.Allow
    val input = (call.input as? JsonObject)?.let { JsonObject(it + (COMMAND_FIELD to JsonPrimitive(text))) }
    return Decision.Edit(input ?: call.input)
}

/** The approval after a key that decided nothing: the edit line typed into, or the diff scrolled. */
private fun undecided(
    state: State,
    approval: Modal.Approval,
    key: Key,
): Modal.Approval {
    val editing = approval.editing
    val typed = key.char?.takeIf { !key.ctrl }
    // The last full window of the proposed diff as the terminal's width lays it out, which the frame draws at.
    val lastTop by lazy { (proposedRows(state, approval.call, state.term.first).size - DIFF_ROWS).coerceAtLeast(0) }
    return when {
        editing != null && key.code == KeyCode.Named.Esc -> {
            approval.copy(editing = null)
        }

        editing != null && key.code == KeyCode.Named.Backspace -> {
            approval.copy(editing = editing.dropLastCodePoint())
        }

        editing != null -> {
            approval.copy(editing = editing + typed.orEmpty())
        }

        key.char == "e" && editable(approval.call) -> {
            approval.copy(editing = bashCommand(approval.call))
        }

        key.code == KeyCode.Named.PageDown -> {
            approval.copy(
                scroll = (approval.scroll + DIFF_ROWS).coerceAtMost(lastTop),
            )
        }

        key.code == KeyCode.Named.PageUp -> {
            approval.copy(scroll = (approval.scroll - DIFF_ROWS).coerceAtLeast(0))
        }

        else -> {
            approval
        }
    }
}

internal fun editable(call: ToolCall): Boolean = call.name == "bash"

/** The command as the model wrote it; the subject stands in for an input that carries none. */
private fun bashCommand(call: ToolCall): String = call.input.stringOrNull(COMMAND_FIELD) ?: call.subject
