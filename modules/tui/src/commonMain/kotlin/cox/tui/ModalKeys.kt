package cox.tui

import cox.protocol.Decision
import cox.protocol.Level
import cox.protocol.SlashCommand
import cox.protocol.Submission

/**
 * A key for the [open] modal, which the caller took out of the slot: putting it back keeps it open. Only the keys a
 * session needs to go on are here; the modal, picker and overlay slices bring the rest of the archive's.
 */
internal fun modalKey(
    state: State,
    open: Modal,
    key: Key,
): List<Cmd> =
    when (open) {
        is Modal.Approval -> approvalKey(state, open, key)
        is Modal.Question -> questionKey(state, open, key)
        is Modal.Choose -> pickerKey(state, open.picker, key)
        is Modal.Diff -> emptyList<Cmd>().also { state.modal = scrolled(open, key) }
        Modal.Help, Modal.Context -> emptyList<Cmd>().also { if (!closes(key)) state.modal = open }
    }

private fun closes(key: Key): Boolean = key.code == KeyCode.Named.Esc || key.char == "?"

private fun scrolled(
    diff: Modal.Diff,
    key: Key,
): Modal? =
    when {
        closes(key) || (key.ctrl && key.char == "g") -> null
        key.code == KeyCode.Named.PageDown -> diff.scrolledBy(PAGE_LINES)
        key.code == KeyCode.Named.PageUp -> diff.scrolledBy(-PAGE_LINES)
        else -> diff
    }

/** `y` or `Enter` allows once, `s` for the session, `n` or `Esc` denies. */
private fun approvalKey(
    state: State,
    approval: Modal.Approval,
    key: Key,
): List<Cmd> {
    val decision =
        when {
            key.char == "y" || key.code == KeyCode.Named.Enter -> Decision.Allow
            key.char == "s" -> Decision.AllowForSession
            key.char == "n" || key.code == KeyCode.Named.Esc -> Decision.Deny(DENIED)
            else -> null
        }
    if (decision == null) state.modal = approval
    return listOfNotNull(decision?.let { Cmd.Submit(Submission.Approve(approval.call.id, it)) })
}

private const val DENIED = "denied by user"

/**
 * A digit picks that option; `Esc` dismisses, so the tool call fails instead of succeeding with empty text. The
 * think-price question's answer stays in the UI.
 */
private fun questionKey(
    state: State,
    question: Modal.Question,
    key: Key,
): List<Cmd> {
    val picked = key.char?.toIntOrNull()?.let { question.options.getOrNull(it - 1) }
    val answered = picked != null || key.code == KeyCode.Named.Esc
    return when {
        !answered -> emptyList<Cmd>().also { state.modal = question }
        question.call == state.thinkConsent -> thinkConsentAnswered(state, picked)
        else -> listOf(Cmd.Submit(Submission.Answer(question.call, picked)))
    }
}

/** Yes confirms think for the rest of this architect stretch; anything else leaves architect. */
private fun thinkConsentAnswered(
    state: State,
    answer: String?,
): List<Cmd> {
    state.thinkConsent = null
    val yes = answer?.trim()?.lowercase() in setOf("y", "yes")
    if (yes) state.thinkConfirmed = true
    return if (yes) emptyList() else listOf(Cmd.Submit(Submission.Command(SlashCommand("mode", listOf("editor")))))
}

private fun pickerKey(
    state: State,
    picker: Picker,
    key: Key,
): List<Cmd> {
    if (picker.kind == PickerKind.Themes) return themeKey(state, picker, key)
    return when (val pick = picker.key(key)) {
        Pick.Open -> emptyList<Cmd>().also { state.modal = Modal.Choose(picker) }
        Pick.Closed -> emptyList<Cmd>().also { closed(state, picker, key) }
        is Pick.Chosen -> chosen(state, picker.kind, pick.row)
    }
}

/**
 * Backspacing out of a picker also removes the `@` or `/` that opened it, as meant; `Esc` gives back what was typed
 * after the sigil, so a `Tab` that found nothing costs no text.
 */
private fun closed(
    state: State,
    picker: Picker,
    key: Key,
) {
    val sigilPicker = picker.kind == PickerKind.Files || picker.kind == PickerKind.Commands
    when {
        key.code == KeyCode.Named.Backspace && picker.kind != PickerKind.Shell -> {
            state.composer.key(key, state.status.busy)
        }

        sigilPicker -> {
            state.composer.insert(picker.query)
        }

        else -> {}
    }
}

private fun chosen(
    state: State,
    kind: PickerKind,
    row: String,
): List<Cmd> {
    when (kind) {
        PickerKind.Files, PickerKind.Commands -> {
            state.composer.insert("$row ")
        }

        PickerKind.History -> {
            state.composer.setText(state.pastPrompts.firstOrNull { it.first == row }?.second ?: row)
        }

        // Resuming in place needs the loop to hand a session back; until then the command is the answer.
        PickerKind.Sessions -> {
            val id = state.sessions.firstOrNull { it.second == row }?.first ?: row
            notice(state, Level.INFO, "to resume: cox --resume $id")
        }

        PickerKind.Rewind, PickerKind.RewindWhat -> {
            return rewindChosen(state, kind, row)
        }

        PickerKind.Shell -> {
            completeShell(state, row)
        }

        // The theme picker answers its own keys (themeKey) and never gets here.
        PickerKind.Themes -> {}
    }
    return emptyList()
}
