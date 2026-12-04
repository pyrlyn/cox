package cox.tui

import cox.protocol.Level
import cox.render.SyntaxTheme

/** The prefix of a `/theme` row that names a highlighting theme rather than a colour theme. */
private const val SYNTAX_ROW = "syntax: "

/**
 * `/theme [name]`: a name applies and keeps that theme, an unknown one says so; no name opens the picker over
 * [State.themeRows], remembering what is drawn now for `Esc`.
 */
internal fun theme(
    state: State,
    name: String?,
): List<Cmd> =
    when (name) {
        null -> {
            state.themePrev = ThemeLook(state.dark, state.theme, state.syntax)
            state.modal = Modal.Choose(Picker(PickerKind.Themes, state.themeRows))
            emptyList()
        }

        in state.themeRows -> {
            applyThemeChoice(state, name)
        }

        else -> {
            notice(state, Level.WARN, "unknown theme \"$name\"; /theme lists them")
            emptyList()
        }
    }

/**
 * A key on the `/theme` picker. Every key that leaves it open previews the selected row, since this picker, unlike
 * the others, redraws the screen it came from; `Esc` puts back what was drawn before, `Enter` keeps the row.
 */
internal fun themeKey(
    state: State,
    picker: Picker,
    key: Key,
): List<Cmd> =
    when (val pick = picker.key(key)) {
        Pick.Closed -> {
            restoreTheme(state)
            emptyList()
        }

        is Pick.Chosen -> {
            state.themePrev = null
            applyThemeChoice(state, pick.row)
        }

        Pick.Open -> {
            picker.matches.getOrNull(picker.selected)?.let { applyRow(state, it) }
            state.modal = Modal.Choose(picker)
            emptyList()
        }
    }

/** Whether [state] shows the `/theme` picker, the one modal whose hints offer `Ctrl+E`. */
internal fun themePickerOpen(state: State): Boolean = (state.modal as? Modal.Choose)?.picker?.kind == PickerKind.Themes

/** `Enter` on a row, or `/theme <name>`: the row is applied and kept with `cox config set`'s semantics. */
private fun applyThemeChoice(
    state: State,
    row: String,
): List<Cmd> {
    applyRow(state, row)
    val syntax = row.startsWith(SYNTAX_ROW)
    val key = if (syntax) "tui.syntax_theme" else "tui.theme"
    return listOf(Cmd.PersistConfig(key, row.removePrefix(SYNTAX_ROW)))
}

/**
 * One row applied without keeping it. A `syntax: ` row changes only the highlighting; a theme name follows the
 * current background unless its file pins one.
 */
private fun applyRow(
    state: State,
    row: String,
) {
    if (row.startsWith(SYNTAX_ROW)) {
        SyntaxTheme.entries.firstOrNull { it.id == row.removePrefix(SYNTAX_ROW) }?.let { state.syntax = it }
        return
    }
    val file = state.themes.firstOrNull { it.first == row }?.second ?: return
    state.dark = file.variant ?: state.dark
    state.theme = file.theme(state.dark)
}

private fun restoreTheme(state: State) {
    val prev = state.themePrev ?: return
    state.themePrev = null
    state.dark = prev.dark
    state.theme = prev.theme
    state.syntax = prev.syntax
}

/**
 * `Ctrl+E` on the `/theme` picker, which the keymap's global `expand` would otherwise take: the editor replaces the
 * picker on the selected theme, and its `Esc` puts back what was drawn before `/theme` opened, as the picker's `Esc`
 * would. A `syntax: ` row has no tokens to edit, so the picker stays.
 */
internal fun themeEdit(state: State): List<Cmd> {
    val picker = (state.modal as? Modal.Choose)?.picker
    val row = picker?.matches?.getOrNull(picker.selected)
    val prev = state.themePrev ?: ThemeLook(state.dark, state.theme, state.syntax)
    if (row != null && openThemeEditor(state, row, prev.theme, prev.dark)) {
        // The editor puts back only the colours, so a syntax row the picker previewed is undone now.
        state.syntax = prev.syntax
        state.themePrev = null
    }
    return emptyList()
}

/** A theme the editor saved under a new name becomes a row after the colour themes, before the `syntax: ` rows. */
internal fun addThemeRow(
    state: State,
    stem: String,
) {
    if (stem in state.themeRows) return
    val syntaxAt = state.themeRows.indexOfFirst { it.startsWith(SYNTAX_ROW) }
    val at = if (syntaxAt < 0) state.themeRows.size else syntaxAt
    state.themeRows = state.themeRows.toMutableList().also { it.add(at, stem) }
}
