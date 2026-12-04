package cox.tui

import cox.protocol.Diff
import cox.render.Line
import cox.render.Modifier
import cox.render.Theme
import cox.render.diffLines
import cox.render.diffViewLines
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The `Ctrl+G` view's keys and the word diff, from the archive's `tests/it/diff.rs`. */
class DiffViewKeysTest {
    private fun scroll(state: State): Int = assertIs<Modal.Diff>(state.modal, "not the diff view").scroll

    @Test
    fun diffViewScrollsByPageAndEscClosesIt() {
        val state = fresh()
        update(state, Msg.Diff(DiffPatches.TWO_FILES))
        press(state, KeyCode.Named.PageDown)
        val down = scroll(state)
        assertTrue(down > 0 && down < DiffPatches.TWO_FILES.lines().size, "$down")
        press(state, KeyCode.Named.PageUp)
        assertEquals(0, scroll(state))
        press(state, KeyCode.Named.Esc)
        assertNull(state.modal)
    }

    @Test
    fun diffViewSaysNoChangesForAnEmptyOrAbsentDiff() {
        for (answer in listOf("", null)) {
            val state = fresh()
            update(state, Msg.Diff(answer))
            val text = assertIs<Modal.Diff>(state.modal).text
            assertEquals("  no changes", diffViewLines(text, state.look(NARROW)).last().text)
        }
    }

    /** The wheel stops at the view's last line, as `PageDown` does, so scrolling back up answers at once. */
    @Test
    fun wheelScrollsTheViewWithinItsLines() {
        val state = fresh()
        update(state, Msg.Diff((0 until LINES).joinToString("\n") { "line $it" }))
        update(state, Msg.Wheel(up = false))
        assertEquals(WHEEL_LINES, scroll(state))
        repeat(LINES) { update(state, Msg.Wheel(up = false)) }
        assertEquals(LINES - 1, scroll(state))
        update(state, Msg.Wheel(up = true))
        assertEquals(LINES - 1 - WHEEL_LINES, scroll(state))
        repeat(LINES) { update(state, Msg.Wheel(up = true)) }
        assertEquals(0, scroll(state))
    }

    @Test
    fun wordDiffHighlightsChangedWords() {
        val state = fresh()
        val diff =
            Diff("src/loop.rs", "@@ -1 +1 @@\n-let total = price * count;\n+let total = price * quantity + tax;\n")
        val out = diffLines(diff, state.look(STACKED))

        fun span(
            row: Int,
            text: String,
        ) = out[row].spans.first { text in it.text }.style
        assertEquals(state.theme.diffDel, span(DEL_ROW, "count").fg)
        assertEquals(state.theme.diffAdd, span(ADD_ROW, "quantity").fg)
        assertTrue(Modifier.DIM in span(ADD_ROW, "price").modifiers)
        val marked = out.joinToString("\n") { marked(it, state.theme) }
        assertEquals(InstaSnapshot.fixture("it/it__diff__word_diff_highlights_changed_words.snap").body, marked)
    }

    /** Spans as text with their role marked: `{+added+}`, `[-removed-]`, `~unchanged~`; markers and the rest plain. */
    private fun marked(
        line: Line,
        theme: Theme,
    ): String =
        line.spans.joinToString("") {
            val t = it.text
            when {
                it.style.fg == theme.diffAdd && t.trim() != "+" -> "{+$t+}"
                it.style.fg == theme.diffDel && t.trim() != "-" -> "[-$t-]"
                Modifier.DIM in it.style.modifiers -> "~$t~"
                else -> t
            }
        }

    private companion object {
        const val NARROW = 60
        const val STACKED = 80
        const val LINES = 20
        const val DEL_ROW = 2
        const val ADD_ROW = 3
    }
}
