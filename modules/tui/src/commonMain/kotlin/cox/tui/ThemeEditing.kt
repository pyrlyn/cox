package cox.tui

import cox.render.BuiltInThemes
import cox.render.SyntaxTheme
import cox.render.Theme
import cox.render.formatColor

/**
 * Opens the theme editor on the theme [name] in [State.themes], drawn at once as its preview; `false` when no theme
 * has that name. The theme picker's `Ctrl+E` opens it on its row, passing what was drawn before the picker opened as
 * [before], [beforeDark] and [beforeSyntax], so the editor's `Esc` puts back the same screen the picker's would.
 */
public fun openThemeEditor(
    state: State,
    name: String,
    before: Theme = state.theme,
    beforeDark: Boolean = state.dark,
    beforeSyntax: SyntaxTheme = state.syntax,
): Boolean {
    val file = state.themes.firstOrNull { it.first == name }?.second ?: return false
    val dark = file.variant ?: state.dark
    val editor = ThemeEditor(name, BuiltInThemes.source(name) != null, dark, file)
    state.dark = dark
    state.theme = editor.theme()
    state.modal = Modal.EditTheme(editor, before, beforeDark, beforeSyntax)
    return true
}

/**
 * Every accepted keystroke is drawn at once; `Esc` puts back what was drawn before; a save asks the runtime to write
 * the file, under a `-custom` name for a built-in, which cannot be written in place.
 */
internal fun themeEditorKey(
    state: State,
    open: Modal.EditTheme,
    key: Key,
): List<Cmd> {
    val editor = open.editor
    return when (editor.key(key)) {
        null -> {
            state.theme = editor.theme()
            state.modal = open
            emptyList()
        }

        EditorOutcome.Revert -> {
            state.theme = open.before
            state.dark = open.beforeDark
            state.syntax = open.beforeSyntax
            emptyList()
        }

        EditorOutcome.Save -> {
            val stem = if (editor.builtin) "${editor.name}-custom" else editor.name
            val tokens = editor.edits.map { (token, color) -> token.key to formatColor(color) }
            listOf(Cmd.Fetch(Ask.SaveTheme(stem, editor.dark, tokens)))
        }
    }
}

/**
 * A saved theme joins the list and `/theme`'s rows under its name, or replaces the one it was read from, and is drawn
 * from now on.
 */
internal fun onThemeSaved(
    state: State,
    saved: Msg.ThemeSaved,
) {
    val at = state.themes.indexOfFirst { it.first == saved.stem }
    val entry = saved.stem to saved.file
    state.themes = if (at < 0) state.themes + entry else state.themes.toMutableList().also { it[at] = entry }
    addThemeRow(state, saved.stem)
    val dark = saved.file.variant ?: state.dark
    state.dark = dark
    state.theme = saved.file.theme(dark)
}
