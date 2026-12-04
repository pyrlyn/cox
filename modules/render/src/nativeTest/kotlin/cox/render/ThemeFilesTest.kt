package cox.render

import cox.store.testkit.withHome
import cox.store.testkit.writeBytes
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ThemeFilesTest {
    @Test
    fun aThemeFileRoundTrips() {
        val file =
            parseThemeFile(
                """
                variant = "dark"
                syntax = "InspiredGitHub"

                [tokens]
                accent = { dark = "#7aa2f7", light = "#2e5aac" }
                error = { dark = "#f7768e" }
                system = { dark = "4" }
                """.trimIndent(),
            )
        assertEquals(true, file.variant)
        assertEquals("InspiredGitHub", file.syntax)
        assertEquals(Color.Rgb(0x7a, 0xa2, 0xf7), file.theme(true).accent)
        assertEquals(Color.Rgb(0x2e, 0x5a, 0xac), file.theme(false).accent)
        assertEquals(Theme.light().error, file.theme(false).error)
    }

    @Test
    fun badTomlFailsButAnUnknownTokenDoesNot() {
        assertFailsWith<ThemeFileException> { parseThemeFile("[tokens\n") }
        assertEquals(Theme.dark(), parseThemeFile("[tokens]\nnope = { dark = \"#ffffff\" }\n").theme(true))
    }

    @Test
    fun everyBuiltInParsesAsTomlAsItsTwinDoes() {
        for ((name, twin) in BuiltInThemes.all()) {
            assertEquals(twin, parseThemeFile(assertNotNull(BuiltInThemes.source(name))), name)
        }
    }

    @Test
    fun aMissingFolderListsTheBuiltInsAlone() {
        assertEquals(BuiltInThemes.NAMES, themeCatalog(Path("/does/not/exist/themes")).map { it.first })
    }

    @Test
    fun theCatalogReadsAUserFileUnderItsNameAndSkipsABrokenOne() =
        withHome { home ->
            SystemFileSystem.createDirectories(home)
            writeBytes(Path(home, "nord.toml"), "[tokens]\naccent = { dark = \"#88c0d0\" }\n".encodeToByteArray())
            writeBytes(Path(home, "broken.toml"), "[tokens\n".encodeToByteArray())
            writeBytes(Path(home, "notes.txt"), "not a theme".encodeToByteArray())
            val found = themeCatalog(home)
            assertEquals(BuiltInThemes.NAMES + "nord", found.map { it.first })
            // The broken file is left out with a warning that names it, and nothing else is warned about.
            val warnings = readThemeCatalog(home).warnings
            assertEquals(1, warnings.size, warnings.toString())
            assertTrue("broken.toml" in warnings.single(), warnings.single())
            assertEquals(
                Color.Rgb(0x88, 0xc0, 0xd0),
                found
                    .last()
                    .second
                    .theme(true)
                    .accent,
            )
        }

    @Test
    fun setTokenKeepsCommentsAndChangesOneLine() {
        val source = assertNotNull(BuiltInThemes.source("cox-dark"))
        val out = setToken(source, "accent", true, Color.Rgb(1, 2, 3))
        assertTrue(out.startsWith("# T24.2 built-in"), out)
        assertTrue("variant = \"dark\"" in out, out)
        val before = parseThemeFile(source)
        val after = parseThemeFile(out)
        assertEquals(Color.Rgb(1, 2, 3), after.dark[ThemeToken.ACCENT])
        assertEquals(before.light[ThemeToken.ACCENT], after.light[ThemeToken.ACCENT])
        assertEquals(before.dark[ThemeToken.ERROR], after.dark[ThemeToken.ERROR])
        assertEquals(before.syntax, after.syntax)
        val changed = source.lines().zip(out.lines()).filter { (a, b) -> a != b }
        assertEquals(source.lines().size, out.lines().size)
        assertEquals(listOf("accent = { dark = \"#010203\", light = \"#2e5aac\" }"), changed.map { it.second })
    }

    @Test
    fun setTokenRoundTripsEveryToken() {
        var source = "# mine\n"
        ThemeToken.entries.forEachIndexed { i, token ->
            source = setToken(source, token.key, false, Color.Indexed(i))
            source = setToken(source, token.key, true, Color.Rgb(0, 0, 10 * i))
        }
        assertTrue("# mine" in source, source)
        val file = parseThemeFile(source)
        val dark = file.theme(true).colors()
        val light = file.theme(false).colors()
        ThemeToken.entries.indices.forEach { i ->
            assertEquals(Color.Rgb(0, 0, 10 * i), dark[i])
            assertEquals(Color.Indexed(i), light[i])
        }
    }

    @Test
    fun setTokenWritesIntoATokenTableOfItsOwn() {
        val out = setToken("[tokens.accent]\ndark = \"#000000\" # mine\n", "accent", false, AnsiColor.RED)
        assertEquals("[tokens.accent]\ndark = \"#000000\" # mine\nlight = \"red\"\n", out)
    }

    @Test
    fun setTokenRefusesWhatItCannotEdit() {
        val unknown = assertFailsWith<ThemeFileException> { setToken("", "backgroundd", true, AnsiColor.RED) }
        assertTrue("backgroundd" in unknown.message.orEmpty())
        assertFailsWith<ThemeFileException> { setToken("tokens = 1\n", "text", true, AnsiColor.RED) }
        assertFailsWith<ThemeFileException> { setToken("[tokens]\ntext = \"red\"\n", "text", true, AnsiColor.RED) }
        assertFailsWith<ThemeFileException> { setToken("not toml [", "text", true, AnsiColor.RED) }
    }
}
