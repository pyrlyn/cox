package cox.tui

import cox.render.BuiltInThemes
import cox.render.Color
import cox.render.Glyphs
import cox.render.Theme
import cox.render.ThemeFile
import cox.render.ThemeToken
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

internal fun themeEditor(): ThemeEditor = ThemeEditor("cox-dark", builtin = true, dark = true, file = ThemeFile())

private fun ThemeEditor.press(code: KeyCode.Named): EditorOutcome? = key(Key.of(code))

private fun ThemeEditor.type(text: String) = text.forEach { key(Key.char(it.toString())) }

private fun ThemeEditor.clear() {
    while (input.isNotEmpty()) press(KeyCode.Named.Backspace)
}

private fun ThemeEditor.text(): String = lines(Glyphs.UNICODE, Theme.dark()).joinToString("\n") { it.text }

/** The theme editor: a live preview of every colour that parses, and the save or revert it hands the state. */
class ThemeEditorTest {
    @Test
    fun editorPreviewFollowsValidInput() {
        val editor = themeEditor()
        editor.press(KeyCode.Named.Down)
        editor.press(KeyCode.Named.Down)
        assertEquals(ThemeToken.ACCENT, ThemeToken.entries[editor.selected])
        editor.clear()
        editor.type("#ff0000")
        assertFalse(editor.invalid)
        assertEquals(Color.Rgb(255, 0, 0), editor.theme().accent)
        assertEquals(listOf(ThemeToken.ACCENT to Color.Rgb(255, 0, 0)), editor.edits)
        assertEquals(EditorOutcome.Save, editor.press(KeyCode.Named.Enter))
    }

    @Test
    fun editorInvalidColourIsFlaggedAndNotApplied() {
        val editor = themeEditor()
        val before = editor.theme().text
        editor.clear()
        editor.type("zz")
        assertTrue(editor.invalid)
        assertEquals(before, editor.theme().text)
        assertNull(editor.press(KeyCode.Named.Enter))
        assertTrue("invalid colour" in editor.text())
    }

    @Test
    fun editorEscReverts() {
        assertEquals(EditorOutcome.Revert, themeEditor().press(KeyCode.Named.Esc))
    }

    @Test
    fun editorUpWrapsAndKeepsTheCursorOnScreen() {
        val editor = themeEditor()
        editor.press(KeyCode.Named.Up)
        assertEquals(ThemeToken.MODE_BYPASS, ThemeToken.entries[editor.selected])
        assertTrue("mode_bypass" in editor.text())
    }

    /** Every accepted key redraws the screen in the preview; `Esc` puts back what was drawn when it opened. */
    @Test
    fun theStateDrawsThePreviewAndEscPutsTheOldThemeBack() {
        val state = fresh()
        state.themes = BuiltInThemes.all()
        state.theme = Theme.mono()
        assertTrue(openThemeEditor(state, "cox-dark"))
        assertIs<Modal.EditTheme>(state.modal)
        press(state, KeyCode.Named.Down)
        press(state, KeyCode.Named.Down)
        repeat(assertIs<Modal.EditTheme>(state.modal).editor.input.length) { press(state, KeyCode.Named.Backspace) }
        type(state, "#ff0000")
        assertEquals(Color.Rgb(255, 0, 0), state.theme.accent)
        press(state, KeyCode.Named.Esc)
        assertNull(state.modal)
        assertEquals(Theme.mono(), state.theme)
        assertFalse(openThemeEditor(state, "no-such-theme"))
    }

    /** A built-in is saved under a `-custom` name; the saved file joins the list and is drawn. */
    @Test
    fun saveAsksForACustomCopyOfABuiltInAndTheSavedFileIsDrawn() {
        val state = fresh()
        state.themes = BuiltInThemes.all()
        openThemeEditor(state, "cox-dark")
        press(state, KeyCode.Named.Down)
        press(state, KeyCode.Named.Down)
        repeat(assertIs<Modal.EditTheme>(state.modal).editor.input.length) { press(state, KeyCode.Named.Backspace) }
        type(state, "#ff0000")
        val cmds = press(state, KeyCode.Named.Enter)
        assertEquals(
            listOf<Cmd>(Cmd.Fetch(Ask.SaveTheme("cox-dark-custom", true, listOf("accent" to "#ff0000")))),
            cmds,
        )
        assertNull(state.modal)
        val file = ThemeFile(dark = mapOf(ThemeToken.ACCENT to Color.Rgb(0, 0, 255)))
        update(state, Msg.ThemeSaved("cox-dark-custom", file))
        assertEquals("cox-dark-custom", state.themes.last().first)
        assertEquals(Color.Rgb(0, 0, 255), state.theme.accent)
        update(state, Msg.ThemeSaved("cox-dark-custom", ThemeFile()))
        assertEquals(1, state.themes.count { it.first == "cox-dark-custom" })
    }
}
