package cox.tui

import cox.render.OSC11_QUERY
import cox.render.SyntaxTheme
import cox.render.Theme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val ATTRIBUTES = "\u001b[?62;c"
private const val BLACK = "\u001b]11;rgb:0000/0000/0000\u001b\\"
private const val WHITE = "\u001b]11;rgb:ffff/ffff/ffff\u0007"

/** `tui.theme = "auto"`: the OSC 11 question rides the capability probe, and no answer is dark. */
class BackgroundQueryTest {
    @Test
    fun theBackgroundQuestionGoesBeforeTheAttributesOnlyWhenAsked() {
        val asked = CapsQuery.probe(background = true)
        assertTrue(OSC11_QUERY in asked)
        assertTrue(asked.indexOf(OSC11_QUERY) < asked.indexOf("\u001b[c"), "the attributes stay the backstop")
        assertEquals(CapsQuery.PROBE, CapsQuery.probe(background = false))
    }

    @Test
    fun theReplyDecidesDarkOrLightAndSilenceLeavesItOpen() {
        assertEquals(true, CapsQuery.read(listOf(BLACK, ATTRIBUTES)).first.dark)
        assertEquals(false, CapsQuery.read(listOf(WHITE, ATTRIBUTES)).first.dark)
        val silent = CapsQuery.read(listOf(ATTRIBUTES))
        assertTrue(silent.second)
        assertNull(silent.first.dark)
    }

    @Test
    fun onlyAThemeThatCanFollowTheTerminalAsksAndNeverInsideTmux() {
        val plain = { _: String -> null }
        assertTrue(TuiSettings().asksBackground(plain))
        assertTrue(TuiSettings(theme = "solarized").asksBackground(plain))
        assertFalse(TuiSettings(theme = "dark").asksBackground(plain))
        assertFalse(TuiSettings(theme = "light").asksBackground(plain))
        assertFalse(TuiSettings().asksBackground { if (it == "TMUX") "/tmp/tmux-1/default" else null })
    }

    @Test
    fun autoFollowsTheAnswerAndFallsBackToDark() {
        val light = fresh().also { TuiSettings().apply(it, { null }, backgroundDark = false) }
        assertEquals(Theme.light(), light.theme)
        assertEquals(SyntaxTheme.LIGHT, light.syntax, "code is highlighted for the light background too")
        val unanswered = fresh().also { TuiSettings().apply(it, { null }, backgroundDark = null) }
        assertEquals(Theme.dark(), unanswered.theme)
        assertEquals(SyntaxTheme.DARK, unanswered.syntax)
    }
}
