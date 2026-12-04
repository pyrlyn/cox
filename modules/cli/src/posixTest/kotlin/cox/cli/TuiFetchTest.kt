package cox.cli

import cox.config.userConfigPath
import cox.protocol.Event
import cox.protocol.Level
import cox.store.testkit.readBytes
import cox.store.testkit.withHome
import cox.tui.Ask
import cox.tui.Msg
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

private val ACCENT = listOf("accent" to "#ff0000")

/** The theme editor's save as the runtime answers it, in a scratch home. */
class TuiFetchTest {
    /** The file lands under `<home>/themes` and the user's config selects it for the next session. */
    @Test
    fun aSavedThemeIsWrittenAndSelected() =
        withHome { home ->
            val answers = TuiFetch("", home).saveTheme(Ask.SaveTheme("cox-dark-custom", true, ACCENT))
            val saved = assertIs<Msg.ThemeSaved>(answers.single())
            assertEquals("cox-dark-custom", saved.stem)
            assertTrue(SystemFileSystem.exists(Path(home, "themes", "cox-dark-custom.toml")))
            val config = readBytes(userConfigPath(home)).decodeToString()
            assertTrue("theme = \"cox-dark-custom\"" in config, config)
        }

    /** A refused name is a warning, and neither the folder nor the config is touched. */
    @Test
    fun aRefusedNameIsAWarningAndWritesNothing() =
        withHome { home ->
            val answer = TuiFetch("", home).saveTheme(Ask.SaveTheme("../evil", true, ACCENT)).single()
            val notice = assertIs<Event.Notice>(assertIs<Msg.Session>(answer).event)
            assertEquals(Level.WARN, notice.level)
            assertTrue("not saved" in notice.text, notice.text)
            assertFalse(SystemFileSystem.exists(Path(home, "themes")))
            assertFalse(SystemFileSystem.exists(userConfigPath(home)))
        }
}
