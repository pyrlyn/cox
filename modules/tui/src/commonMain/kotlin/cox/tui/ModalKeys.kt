package cox.tui

import cox.protocol.Level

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
        is Modal.Agents -> agentsKey(state, open, key)
        is Modal.Transcript -> transcriptKey(state, open, key)
        is Modal.EditTheme -> themeEditorKey(state, open, key)
        is Modal.Plugin, is Modal.PluginGrant, is Modal.PluginRemove -> pluginModalKey(state, open, key)
    }

private fun pluginModalKey(
    state: State,
    open: Modal,
    key: Key,
): List<Cmd> =
    when (open) {
        is Modal.PluginGrant -> grantKey(state, open.dialog, key)

        is Modal.PluginRemove -> removeKey(state, open, key)

        // A full-screen plugin overlay has no keys of its own but `Esc`.
        else -> emptyList<Cmd>().also { if (key.code != KeyCode.Named.Esc) state.modal = open }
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

private fun pickerKey(
    state: State,
    picker: Picker,
    key: Key,
): List<Cmd> {
    if (picker.kind == PickerKind.Themes) return themeKey(state, picker, key)
    return when (val pick = picker.key(key)) {
        Pick.Open -> {
            emptyList<Cmd>().also { state.modal = Modal.Choose(picker) }
        }

        Pick.Closed -> {
            emptyList<Cmd>().also { closed(state, picker, key) }
        }

        is Pick.Chosen -> {
            val lang = picker.kind == PickerKind.PluginLang
            if (lang) langChosen(state, pick.row) else chosen(state, picker.kind, pick.row)
        }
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

        // The second step of `/plugin new` answers in pickerKey (langChosen) and never gets here.
        PickerKind.PluginLang -> {}

        PickerKind.Shell -> {
            completeShell(state, row)
        }

        // The theme picker answers its own keys (themeKey) and never gets here.
        PickerKind.Themes -> {}
    }
    return emptyList()
}

/** The second step of `/plugin new` without `--lang`. */
private fun langChosen(
    state: State,
    lang: String,
): List<Cmd> {
    val (name, with) = state.pendingPluginNew ?: return emptyList()
    state.pendingPluginNew = null
    return listOf(Cmd.PluginMgmt(PluginMgmtRequest.New(name, lang, with)))
}
