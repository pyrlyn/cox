package cox.tui

import cox.protocol.Event
import cox.protocol.ItemId
import cox.protocol.ItemKind
import cox.render.Depth
import cox.render.Glyphs
import cox.render.Theme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private fun plain(
    state: State,
    w: Int,
    h: Int,
) = BufferSnapshots.plain(View.render(state, w, h))

/** The archive's editor test drew its lines 48 columns wide. */
private const val EDITOR_COLUMNS = 48

private fun editorShot(g: Glyphs): String =
    BufferSnapshots.plain(Paint(Depth.TRUE).rows(themeEditor().lines(g, Theme.dark()), EDITOR_COLUMNS))

/**
 * [actual], a `Buffer` debug form, against the archive's at [path] where only the status row's text may differ, as
 * [assertFixtureCorrected] allows for the plain form: every style and every other row must match exactly.
 */
private fun assertDebugCorrected(
    path: String,
    actual: String,
) {
    val expected = InstaSnapshot.fixture(path).body.lines()
    val got = actual.lines()
    assertEquals(expected.size, got.size, "$path\n$actual")
    val differing = expected.indices.filter { expected[it] != got[it] }
    assertTrue(differing.size == 1, "$path: rows $differing differ")
    val row = { line: String -> line.trim().removeSurrounding("\"", "\",").trimEnd() }
    assertFixtureCorrectedRow(path, row(expected[differing.single()]), row(got[differing.single()]))
}

private fun assertFixtureCorrectedRow(
    path: String,
    expected: String,
    got: String,
) {
    val ours = got.split(" · ").iterator()
    val kept = expected.split(" · ").all { segment -> ours.asSequence().any { it == segment } }
    assertTrue(kept && got.length > expected.length, "$path: $expected -> $got")
}

/** The agents overlay and a sibling's rollout, the context overlay in each theme, and the theme editor. */
class OverlayScreensTest {
    @Test
    fun agentsOverlayListAndRollout() {
        val state = scene()
        update(state, Msg.Agents(twoSiblings()))
        typeLine(state, "/agents")
        assertFixture("it/it__agents__agents_overlay_list.snap", plain(state, 60, 10))
        press(state, KeyCode.Named.Enter)
        val said = Event.ItemStarted(ItemId.new(), ItemKind.UserMessage("hi from the sibling session", emptyList()))
        update(state, Msg.Rollout(listOf(said)))
        assertFixture("it/it__agents__agents_overlay_rollout.snap", plain(state, 60, 10))
    }

    @Test
    fun contextOverlayInEachTheme() {
        val state = contextScene(scene())
        state.modal = Modal.Context
        for ((name, theme) in listOf("dark" to Theme.dark(), "light" to Theme.light(), "no_color" to Theme.mono())) {
            state.theme = theme
            val buffer = View.render(state, 60, 12)
            assertTrue("68000 of 200000 tokens · 34%" in BufferSnapshots.plain(buffer))
            assertDebugCorrected("unit/cox_tui__view__tests__context_overlay_$name.snap", BufferSnapshots.debug(buffer))
        }
        val unknown = contextScene(scene(), window = null)
        unknown.modal = Modal.Context
        assertTrue("68000 tokens · window unknown" in plain(unknown, 60, 12))
    }

    @Test
    fun themeEditorDark() {
        assertFixture("unit/cox_tui__theme_editor__tests__theme_editor_dark.snap", editorShot(Glyphs.UNICODE))
    }

    @Test
    fun themeEditorAscii() {
        assertFixture("unit/cox_tui__theme_editor__tests__theme_editor_ascii.snap", editorShot(Glyphs.ASCII))
    }

    /** The editor is a band above the composer: the transcript keeps the rows above it. */
    @Test
    fun theEditorIsDrawnAboveTheComposer() {
        val state = scene()
        state.themes = cox.render.BuiltInThemes.all()
        openThemeEditor(state, "cox-dark")
        val rows = plain(state, 60, 15).lines()
        assertEquals(" theme cox-dark · dark", rows[1])
        assertTrue(rows[13].startsWith(">"), rows[13])
    }
}
