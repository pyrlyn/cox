package cox.tui

import cox.render.BuiltInThemes
import cox.render.Glyphs
import cox.render.Theme
import kotlin.test.Test

private const val FRAME_COLS = 40
private const val FRAME_ROWS = 8
private const val SESSION_COLS = 50

/** The archive's picker screens: the `@` and `/` lists over the composer, `/theme`, and the picker's own rows. */
class PickerScreensTest {
    private fun frame(state: State) = BufferSnapshots.plain(View.render(state, FRAME_COLS, FRAME_ROWS))

    private fun rows(
        picker: Picker,
        width: Int,
    ) = BufferSnapshots.plain(Paint(scene().depth).rows(picker.lines(Glyphs.UNICODE, Theme.dark()), width))

    @Test
    fun composerAtMentionOpen() {
        val state = scene()
        state.files = listOf("README.md", "src/lib.rs", "src/main.rs", "tests/frames.rs")
        type(state, "look at @ma")
        assertFixture("it/it__frames__composer_at_mention_open.snap", frame(state))
    }

    @Test
    fun composerSlashPalette() {
        val state = scene()
        type(state, "/mo")
        assertFixture("it/it__frames__composer_slash_palette.snap", frame(state))
    }

    @Test
    fun filePickerOnAtMention() {
        val state = screenshotScene()
        state.files = listOf("README.md", "src/loop.rs", "src/context.rs", "src/compact.rs", "tests/loop.rs")
        type(state, "look at @loop")
        assertFixtureCorrected("screens/screenshots__screen_file_picker_on_at_mention.snap", shot(state))
    }

    @Test
    fun slashCommandPalette() {
        val state = screenshotScene()
        type(state, "/mo")
        assertFixtureCorrected("screens/screenshots__screen_slash_command_palette.snap", shot(state))
    }

    /** `/theme` over the session, live: the built-ins and a syntax row. */
    @Test
    fun themePickerOverTheBuiltIns() {
        val state = screenshotScene()
        state.user("make it yours")
        val turn = state.startTurn()
        state.reply("Pick a theme — the screen previews each row.", true)
        state.endTurn(turn)
        state.themeRows = listOf("cox-dark", "cox-light", "system", "syntax: Solarized (dark)")
        state.themes = BuiltInThemes.all()
        typeLine(state, "/theme")
        assertFixtureCorrected("screens/screenshots__screen_theme_picker_over_the_built_ins.snap", shot(state))
    }

    /** A fork under its parent and a handoff of the fork one level deeper. */
    @Test
    fun sessionsNestChildren() {
        val picker =
            Picker(
                PickerKind.Sessions,
                listOf(
                    sessionEntry(0, "auth work", "/tmp/work", "3h", 0.83),
                    sessionEntry(1, "auth: try b", "/tmp/work", "2h", 0.10),
                    sessionEntry(2, "auth: handoff", "/tmp/work", "now", 0.01),
                    sessionEntry(0, "docs", "/tmp/work", "9d", 0.01),
                ),
            )
        assertFixture(
            "unit/cox_tui__picker__tests__picker_sessions_snapshot_nests_children.snap",
            rows(picker, SESSION_COLS),
        )
    }

    /** Built-ins, a user file and a syntax row share one list. */
    @Test
    fun themesList() {
        val picker =
            Picker(PickerKind.Themes, listOf("cox-dark", "cox-light", "system", "nord", "syntax: Solarized (dark)"))
        assertFixture("unit/cox_tui__picker__tests__picker_themes_snapshot.snap", rows(picker, FRAME_COLS))
    }
}
