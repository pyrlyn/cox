package cox.tui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The archive's vim tables (tests/it/vim.rs), pressed into the composer with vim on. */
class VimTest {
    /** `⎋` is `Esc`, `↻` is `Ctrl+R`; everything else is typed as is. */
    private fun press(
        c: Composer,
        keys: String,
    ) {
        TextLines.codePoints(keys).forEach { ch ->
            val key =
                when (ch) {
                    "⎋" -> Key.of(KeyCode.Named.Esc)
                    "↻" -> Key.char("r", Modifier.Ctrl)
                    else -> Key.char(ch)
                }
            c.key(key, busy = false)
        }
    }

    @Test
    fun keypressTable() {
        val c = Composer()
        c.setVim(true)
        c.setText("one two three\nfour five")
        val table =
            listOf(
                Triple("⎋", "one two three\nfour five", Pos(1, 9) to VimMode.Normal),
                Triple("k0", "one two three\nfour five", Pos(0, 0) to VimMode.Normal),
                Triple("w", "one two three\nfour five", Pos(0, 4) to VimMode.Normal),
                Triple("3l", "one two three\nfour five", Pos(0, 7) to VimMode.Normal),
                Triple("$", "one two three\nfour five", Pos(0, 13) to VimMode.Normal),
                Triple("b", "one two three\nfour five", Pos(0, 8) to VimMode.Normal),
                Triple("j", "one two three\nfour five", Pos(1, 8) to VimMode.Normal),
                Triple("0x", "one two three\nour five", Pos(1, 0) to VimMode.Normal),
                Triple("2x", "one two three\nr five", Pos(1, 0) to VimMode.Normal),
                Triple("kdd", "r five", Pos(0, 0) to VimMode.Normal),
                Triple("yyp", "r five\nr five", Pos(1, 0) to VimMode.Normal),
                Triple("i", "r five\nr five", Pos(1, 0) to VimMode.Insert),
                Triple("X⎋", "r five\nXr five", Pos(1, 1) to VimMode.Normal),
                Triple("a", "r five\nXr five", Pos(1, 2) to VimMode.Insert),
                Triple("⎋o", "r five\nXr five\n", Pos(2, 0) to VimMode.Insert),
                Triple("new⎋", "r five\nXr five\nnew", Pos(2, 3) to VimMode.Normal),
                // `dd` on the last line takes the newline before it too.
                Triple("dd", "r five\nXr five", Pos(1, 0) to VimMode.Normal),
            )
        for ((keys, text, end) in table) {
            press(c, keys)
            assertEquals(text, c.text, "text after $keys")
            assertEquals(end.first, c.cursor, "cursor after $keys")
            assertEquals(end.second, c.vimMode, "mode after $keys")
        }
    }

    @Test
    fun motionsAndOperators() = check(VimCases.motionsAndOperators)

    @Test
    fun textObjects() = check(VimCases.textObjects)

    @Test
    fun visualModes() = check(VimCases.visual)

    @Test
    fun vimOffLeavesKeysAlone() {
        val c = Composer()
        press(c, "hjkl")
        assertEquals("hjkl", c.text)
        assertNull(c.vimMode)
    }

    /** Each row starts from its text in insert mode with the cursor at its end, presses `Esc`, then its keys. */
    private fun check(rows: List<VimCases.Case>) {
        val failures =
            rows.mapNotNull { row ->
                val c = Composer()
                c.setVim(true)
                c.setText(row.start)
                press(c, "⎋" + row.keys)
                val got = Triple(c.text, c.cursor, c.vimMode)
                val want = Triple(row.text, row.cursor, row.mode)
                if (got == want) null else "${row.name}: want $want, got $got"
            }
        assertEquals(emptyList(), failures)
    }
}
