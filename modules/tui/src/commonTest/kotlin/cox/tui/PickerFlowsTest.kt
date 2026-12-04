package cox.tui

import cox.protocol.Level
import cox.render.BuiltInThemes
import cox.render.SyntaxTheme
import cox.render.ThemeFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun openPicker(state: State): Picker = (state.modal as Modal.Choose).picker

/** The archive's picker flows through the update function: `@`, `/`, `Tab` on a `git` line. */
class PickerFlowsTest {
    @Test
    fun atMentionRanksTheFilesAndTabTakesTheChoice() {
        val state = fresh()
        state.files = listOf("README.md", "src/lib.rs", "src/main.rs", "tests/frames.rs")
        type(state, "look at @ma")
        assertEquals(listOf("src/main.rs"), openPicker(state).matches)
        assertTrue(press(state, KeyCode.Named.Tab).isEmpty())
        assertEquals("look at @src/main.rs ", state.composer.text)
        assertNull(state.modal)
    }

    @Test
    fun slashPaletteRanksModeAboveModelAndBackspacingOutRemovesTheSlash() {
        val state = fresh()
        type(state, "/mo")
        assertEquals(listOf("mode", "model", "permissions"), openPicker(state).matches)
        press(state, KeyCode.Named.Enter)
        assertEquals("/mode ", state.composer.text)
        val empty = fresh()
        type(empty, "/")
        press(empty, KeyCode.Named.Backspace)
        assertNull(empty.modal)
        assertTrue(empty.composer.isEmpty)
    }

    @Test
    fun tabCompletesAMentionAndEscGivesTheQueryBack() {
        val state = fresh()
        state.files = listOf("README.md", "src/main.rs")
        state.composer.setText("look at @mai")
        press(state, KeyCode.Named.Tab)
        val picker = openPicker(state)
        assertEquals(PickerKind.Files to "mai", picker.kind to picker.query)
        assertEquals(listOf("src/main.rs"), picker.matches)
        press(state, KeyCode.Named.Enter)
        assertEquals("look at @src/main.rs ", state.composer.text)
        state.composer.setText("/hel")
        press(state, KeyCode.Named.Tab)
        assertEquals(PickerKind.Commands, openPicker(state).kind)
        press(state, KeyCode.Named.Esc)
        assertEquals("/hel", state.composer.text)
    }

    @Test
    fun shellTabOffersASubcommandABranchOrAPathByPosition() {
        assertEquals("checkout", offered(tabAfter("git ch"))[0])
        assertEquals(listOf("main"), offered(tabAfter("git checkout ma")))
        assertEquals(listOf("src/lib.rs"), offered(tabAfter("git add sr")))
    }

    @Test
    fun shellTabOnAnotherCommandOpensNothing() {
        assertNull(tabAfter("ls ").modal)
    }

    @Test
    fun shellChoiceReplacesTheWordBeingTyped() {
        val state = tabAfter("git checkout ma")
        press(state, KeyCode.Named.Enter)
        assertNull(state.modal)
        assertEquals("git checkout main ", state.composer.text)
    }

    @Test
    fun backspaceOutOfTheShellPickerLeavesTheLine() {
        val state = tabAfter("git ")
        press(state, KeyCode.Named.Backspace)
        assertNull(state.modal)
        assertEquals("git ", state.composer.text)
    }

    /** Types [line] into a fresh composer and presses `Tab`. */
    private fun tabAfter(line: String): State {
        val state = fresh()
        state.files = listOf("src/lib.rs", "README.md")
        state.gitBranches = listOf("main", "feature/x")
        type(state, line)
        press(state, KeyCode.Named.Tab)
        return state
    }

    private fun offered(state: State): List<String> {
        val picker = openPicker(state)
        assertEquals(PickerKind.Shell, picker.kind)
        return picker.matches
    }
}

/** `/theme`: a preview on every move, `Esc` back to what was drawn, `Enter` or a name kept in the config. */
class ThemePickerTest {
    private fun opened(rows: List<String> = listOf("cox-dark", "cox-light", "syntax: base16")): State {
        val state = fresh()
        state.themeRows = rows
        state.themes = BuiltInThemes.all().take(2)
        typeLine(state, "/theme")
        return state
    }

    private fun drawn(state: State) = Triple(state.dark, state.theme, state.syntax)

    @Test
    fun previewRevertsOnEsc() {
        val state = fresh()
        val before = drawn(state)
        val open = opened()
        assertEquals(PickerKind.Themes, openPicker(open).kind, "/theme with no argument opens the picker")
        press(open, KeyCode.Named.Down)
        assertNotEquals(before, drawn(open), "moving the cursor previews the selected theme")
        press(open, KeyCode.Named.Esc)
        assertEquals(before, drawn(open), "Esc restores the theme active before the picker opened")
        assertNull(open.modal)
    }

    @Test
    fun enterKeepsTheRowInTheConfig() {
        val state = opened()
        press(state, KeyCode.Named.Down)
        assertEquals(listOf(Cmd.PersistConfig("tui.theme", "cox-light")), press(state, KeyCode.Named.Enter))
        assertEquals(false, state.dark)
        assertNull(state.modal)
        val syntax = opened()
        repeat(2) { press(syntax, KeyCode.Named.Down) }
        assertEquals(listOf(Cmd.PersistConfig("tui.syntax_theme", "base16")), press(syntax, KeyCode.Named.Enter))
    }

    @Test
    fun aNamedThemeAppliesAndAnUnknownOneSaysSo() {
        val state = fresh()
        state.themeRows = listOf("cox-dark", "cox-light")
        state.themes = BuiltInThemes.all().take(2)
        assertEquals(listOf(Cmd.PersistConfig("tui.theme", "cox-light")), typeLine(state, "/theme cox-light"))
        assertEquals(false, state.dark)
        assertTrue(typeLine(state, "/theme nord").isEmpty())
        assertEquals(Cell.Notice(Level.WARN, "unknown theme \"nord\"; /theme lists them"), state.transcript.last())
    }

    @Test
    fun onlyTheThemePickerOffersCtrlEAndTakesIt() {
        val state = opened()
        assertTrue(hintLine(state, WIDE).text.endsWith("Ctrl+E theme edit"), hintLine(state, WIDE).text)
        press(state, Key.char("e", Modifier.Ctrl))
        assertEquals("cox-dark", assertIs<Modal.EditTheme>(state.modal).editor.name)
        state.files = listOf("a")
        press(state, KeyCode.Named.Esc)
        type(state, "@")
        assertTrue("theme edit" !in hintLine(state, WIDE).text, hintLine(state, WIDE).text)
    }

    /** The editor replaces the picker, and its `Esc` puts back what was drawn before `/theme`, as the picker's does. */
    @Test
    fun ctrlEEditsTheSelectedThemeAndEscRestoresTheScreenBeforeThePicker() {
        val before = drawn(fresh())
        val state = opened(listOf("cox-dark", "cox-light", "syntax: ${SyntaxTheme.LIGHT.id}"))
        repeat(2) { press(state, KeyCode.Named.Down) }
        press(state, KeyCode.Named.Up)
        press(state, Key.char("e", Modifier.Ctrl))
        assertEquals("cox-light", assertIs<Modal.EditTheme>(state.modal).editor.name)
        assertEquals(false, state.dark, "the editor draws its theme at once")
        assertEquals(SyntaxTheme.LIGHT, state.syntax, "the picker's syntax preview stays while the editor is open")
        press(state, KeyCode.Named.Esc)
        assertNull(state.modal)
        assertEquals(before, drawn(state))
        val syntax = opened()
        repeat(2) { press(syntax, KeyCode.Named.Down) }
        press(syntax, Key.char("e", Modifier.Ctrl))
        assertEquals(PickerKind.Themes, openPicker(syntax).kind, "a syntax row has no tokens to edit")
    }

    /** A theme the editor saved is a `/theme` row from then on, after the colour themes and before the syntax rows. */
    @Test
    fun aSavedThemeJoinsTheRows() {
        val state = opened()
        press(state, KeyCode.Named.Esc)
        update(state, Msg.ThemeSaved("cox-dark-custom", ThemeFile()))
        update(state, Msg.ThemeSaved("cox-dark-custom", ThemeFile()))
        assertEquals(listOf("cox-dark", "cox-light", "cox-dark-custom", "syntax: base16"), state.themeRows)
        assertEquals(
            listOf(Cmd.PersistConfig("tui.theme", "cox-dark-custom")),
            typeLine(state, "/theme cox-dark-custom"),
        )
    }

    private companion object {
        const val WIDE = 200
    }
}
