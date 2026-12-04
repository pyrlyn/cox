package cox.render

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GlyphsTest {
    private fun resolve(
        setting: String,
        vararg icons: Pair<String, String>,
    ) = resolveGlyphs(setting, icons.toMap(), { null }, COLUMNS)

    @Test
    fun theAsciiSetIsAsciiOnly() {
        val all = Glyph.entries.map { Glyphs.ASCII[it] } + Glyphs.ASCII.spinner
        for (s in all) assertTrue(s.all { it.code < 128 }, "$s is not ASCII")
    }

    @Test
    fun aNonUtf8LocaleFallsBackToAscii() {
        assertTrue(utf8("xterm-256color", "en_US.UTF-8"))
        assertTrue(utf8("xterm-256color", null))
        assertFalse(utf8("xterm-256color", "en_US.ISO-8859-1"))
        assertFalse(utf8("dumb", "en_US.UTF-8"))
        val env = mapOf("TERM" to "xterm", "LC_ALL" to "C", "LANG" to "en_US.UTF-8")
        assertEquals(Glyphs.ASCII, resolveGlyphs("auto", emptyMap(), env::get, COLUMNS))
    }

    @Test
    fun anIconOverrideReplacesOneGlyphAndKeepsTheRest() {
        val g = resolve("unicode", "tool" to "󰅱", "nope" to "!")
        assertEquals("󰅱", g.tool)
        assertEquals(Glyphs.UNICODE.ok, g.ok)
    }

    @Test
    fun anOverrideIsSanitisedAndAWideOneIsRefused() {
        val g = resolve("ascii", "ok" to "\u001b[31mA", "fail" to "AAA")
        assertEquals("A", g.ok)
        assertEquals(Glyphs.ASCII.fail, g.fail)
    }

    @Test
    fun theSpinnerCyclesItsFrames() {
        assertEquals(Glyphs.ASCII.spin(0), Glyphs.ASCII.spin(4))
        assertEquals("/", Glyphs.ASCII.spin(1))
    }
}
