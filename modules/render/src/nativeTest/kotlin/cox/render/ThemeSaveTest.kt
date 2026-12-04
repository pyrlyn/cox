package cox.render

import cox.store.testkit.readBytes
import cox.store.testkit.withHome
import cox.store.testkit.writeBytes
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private val ACCENT = listOf("accent" to "#ff0000")

/** The theme editor's save: only a plain file name inside the themes folder, and the file reads as what was saved. */
class ThemeSaveTest {
    /** The name is all that keeps the write inside the folder, so a separator, `..` or an absolute path is refused. */
    @Test
    fun saveRejectsAPathStem() =
        withHome { home ->
            val dir = Path(home, "themes")
            for (stem in listOf("../evil", "a/b", "/abs", "a..b", "", "Upper", ".hidden")) {
                assertFailsWith<ThemeFileException>(stem) { saveThemeFile(dir, stem, true, ACCENT) }
            }
            assertFalse(SystemFileSystem.exists(Path(home, "evil.toml")))
            assertFalse(SystemFileSystem.exists(dir), "a refused name created nothing")
        }

    /** A `-custom` name starts from its built-in's own text, and the written file parses to what was returned. */
    @Test
    fun saveWritesACustomCopyOfABuiltIn() =
        withHome { home ->
            val dir = Path(home, "themes")
            val file = saveThemeFile(dir, "cox-dark-custom", true, ACCENT)
            val written = readBytes(Path(dir, "cox-dark-custom.toml")).decodeToString()
            assertEquals(parseThemeFile(written), file)
            assertEquals(Color.Rgb(255, 0, 0), file.theme(true).accent)
            val builtIn = parseThemeFile(assertNotNull(BuiltInThemes.source("cox-dark")))
            assertEquals(builtIn.copy(dark = builtIn.dark + (ThemeToken.ACCENT to Color.Rgb(255, 0, 0))), file)
        }

    /** A user's own file is edited in place, its comments kept; a colour that does not read changes nothing. */
    @Test
    fun saveEditsAUserFileInPlace() =
        withHome { home ->
            val dir = Path(home, "themes")
            SystemFileSystem.createDirectories(dir)
            val path = Path(dir, "nord.toml")
            writeBytes(path, "# mine\n[tokens]\naccent = { dark = \"#88c0d0\" }\n".encodeToByteArray())
            saveThemeFile(dir, "nord", false, ACCENT)
            val written = readBytes(path).decodeToString()
            assertTrue(written.startsWith("# mine\n"), written)
            assertEquals(Color.Rgb(0x88, 0xc0, 0xd0), parseThemeFile(written).theme(true).accent)
            assertEquals(Color.Rgb(255, 0, 0), parseThemeFile(written).theme(false).accent)
            assertFailsWith<ThemeFileException> { saveThemeFile(dir, "nord", true, listOf("accent" to "nope")) }
            assertEquals(written, readBytes(path).decodeToString())
        }
}
