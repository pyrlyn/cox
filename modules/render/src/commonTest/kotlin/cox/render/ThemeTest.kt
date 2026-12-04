package cox.render

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ThemeTest {
    private fun file(json: String) = ThemeFile.of(Json.parseToJsonElement(json).jsonObject)

    @Test
    fun monoResetsEveryToken() {
        assertTrue(Theme.mono().colors().all { it == Color.Reset })
    }

    @Test
    fun darkAndLightShareHuesButNotGreys() {
        assertEquals(Theme.dark().error, Theme.light().error)
        assertEquals(Theme.dark().selection, Theme.light().selection)
        assertNotEquals(Theme.dark().dim, Theme.light().dim)
        assertNotEquals(Theme.dark().border, Theme.light().border)
    }

    @Test
    fun anOverlayChangesOnlyTheTokensItNames() {
        val theme = Theme.dark().with(mapOf(ThemeToken.ERROR to Color.Rgb(220, 20, 60)))
        assertEquals(Color.Rgb(220, 20, 60), theme.error)
        assertEquals(Theme.dark().tool, theme.tool)
    }

    @Test
    fun tokensNameEveryColourInOrder() {
        ThemeToken.entries.forEachIndexed { i, token ->
            val colors = Theme.mono().with(mapOf(token to Color.Indexed(i))).colors()
            assertEquals(Color.Indexed(i), colors[i], token.key)
            assertEquals(1, colors.count { it == Color.Indexed(i) }, token.key)
            assertEquals(token, ThemeToken.of(token.key))
        }
        assertEquals(17, ThemeToken.entries.size)
    }

    @Test
    fun aThemeFileOverlaysEachHalfAndPinsItsVariant() {
        val f =
            file(
                """{"variant": "dark", "syntax": "InspiredGitHub", "tokens": {
                "accent": {"dark": "#7aa2f7", "light": "#2e5aac"}, "error": {"dark": "#f7768e"},
                "system": {"dark": "4"}, "nope": {"dark": "#ffffff"}, "dim": {"dark": "not-a-colour"}}}""",
            )
        assertEquals(true, f.variant)
        assertEquals("InspiredGitHub", f.syntax)
        assertEquals(Color.Rgb(0x7a, 0xa2, 0xf7), f.theme(true).accent)
        assertEquals(Color.Rgb(0xf7, 0x76, 0x8e), f.theme(true).error)
        assertEquals(Theme.dark().dim, f.theme(true).dim)
        assertEquals(Color.Rgb(0x2e, 0x5a, 0xac), f.theme(false).accent)
        assertEquals(Theme.light().error, f.theme(false).error)
    }

    @Test
    fun anUnknownTokenIsNotAnError() {
        assertEquals(Theme.dark(), file("""{"tokens": {"nope": {"dark": "#ffffff"}}}""").theme(true))
    }

    @Test
    fun parseColorReadsHexIndexAndNames() {
        assertEquals(Color.Rgb(0x7a, 0xa2, 0xf7), parseColor("#7aa2f7"))
        assertEquals(Color.Indexed(9), parseColor("9"))
        assertEquals(AnsiColor.CYAN, parseColor("cyan"))
        assertNull(parseColor("not-a-colour"))
        assertNull(parseColor("#zzzzzz"))
        assertNull(parseColor("#fff"))
        assertNull(parseColor("256"))
    }

    @Test
    fun formatColorInvertsParseColor() {
        val colors =
            listOf(Color.Reset, Color.Rgb(0, 0, 0), Color.Rgb(0xab, 0xcd, 0xef)) +
                AnsiColor.entries +
                (0..255).map { Color.Indexed(it) }
        for (color in colors) assertEquals(color, parseColor(formatColor(color)), "$color")
        assertEquals("#abcdef", formatColor(Color.Rgb(0xab, 0xcd, 0xef)))
    }

    @Test
    fun everyBuiltInParsesInListOrder() {
        assertEquals(
            listOf("cox-dark", "cox-light", "cox-dark-daltonized", "cox-light-daltonized", "system"),
            BuiltInThemes.all().map { it.first },
        )
        val dark = BuiltInThemes.all().first().second
        assertEquals(true, dark.variant)
        assertEquals("base16-ocean.dark", dark.syntax)
        assertEquals(Color.Rgb(0x7a, 0xa2, 0xf7), dark.theme(true).accent)
    }

    @Test
    fun builtInSourceNamesEveryBuiltIn() {
        for (name in BuiltInThemes.NAMES) assertNotNull(BuiltInThemes.source(name), name)
        assertTrue(assertNotNull(BuiltInThemes.source("cox-dark")).startsWith("# T24.2 built-in"))
        assertNull(BuiltInThemes.source("mine"))
    }

    @Test
    fun lightAndDarkNeverAskTheBackground() {
        assertEquals(false, resolveTheme("light", null, emptyList()).dark)
        assertEquals(true, resolveTheme("dark", null, emptyList()).dark)
    }

    @Test
    fun autoAndAnUnpinnedThemeShareTheOneBackgroundRead() {
        assertEquals(false, resolveTheme("auto", false, emptyList()).dark)
        assertEquals(false, resolveTheme("nord", false, listOf("nord" to ThemeFile())).dark)
        val pinned = resolveTheme("cox-dark", false, BuiltInThemes.all())
        assertEquals(true, pinned.dark)
        assertEquals("base16-ocean.dark", pinned.syntax)
    }

    @Test
    fun anUnknownNameWarnsAndFallsBackToDark() {
        val resolved = resolveTheme("no-such-theme", false, emptyList())
        assertTrue(resolved.dark)
        assertEquals(Theme.dark(), resolved.theme)
        assertNotNull(resolved.warning)
    }

    @Test
    fun anUnknownSyntaxThemeFallsBackToTheBackgroundsOcean() {
        assertEquals(SyntaxTheme.DARK, SyntaxTheme.pick(true, "no-such-theme"))
        assertEquals(SyntaxTheme.LIGHT, SyntaxTheme.pick(false, "no-such-theme"))
        assertEquals(SyntaxTheme.LIGHT, SyntaxTheme.pick(true, "base16-ocean.light"))
    }

    @Test
    fun syntaxColoursFollowBase16Ocean() {
        assertEquals(Color.Rgb(180, 142, 173), SyntaxTheme.DARK.color("keyword"))
        assertEquals(Color.Rgb(143, 161, 179), SyntaxTheme.DARK.color("function"))
        assertEquals(Color.Rgb(143, 161, 179), SyntaxTheme.DARK.color("function.method"))
        assertEquals(Color.Rgb(192, 197, 206), SyntaxTheme.DARK.color(null))
        assertEquals(Color.Rgb(192, 197, 206), SyntaxTheme.DARK.color("nothing.known"))
        assertNotEquals(SyntaxTheme.DARK.color(null), SyntaxTheme.LIGHT.color(null))
    }
}
