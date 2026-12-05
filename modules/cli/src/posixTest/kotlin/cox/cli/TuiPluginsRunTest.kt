package cox.cli

import cox.store.testkit.withHome
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import tessera.terminal.KeyCode
import tessera.terminal.KeyEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Columns enough for every status segment, a plugin's included. */
private const val WIDE = 200

/** The session's plugins through the terminal: the surfaces fixture in a scratch home, its grant, `/plugin new`. */
class TuiPluginsRunTest {
    /**
     * The surfaces fixture, linked and granted: its status segment is drawn, and `/glance:glance` and the leader key
     * `g` each reach the plugin, which counts and answers with a notice. It declares no panel or overlay, so those
     * are held to the state and the screen tests in `:tui` instead.
     */
    @Test
    fun aGrantedPluginDrawsItsSegmentAndAnswersItsCommandAndKey() =
        withHome { root ->
            val scratch = Scratch(root)
            assertEquals(EXIT_OK, scratch.plugin("link", pluginFixture("surfaces"), "--yes").exit)
            val leader = KeyEvent(KeyCode.Char, "k", ctrl = true)
            val glance = keys("/") + KeyEvent(KeyCode.Escape) + keys("glance:glance") + KeyEvent(KeyCode.Enter)
            // A plugin segment is the first to go when the row is short, so the screen is wide enough to keep it.
            val terminal = DrivenTerminal("hello again", glance + leader + keys("g"), width = WIDE)
            val (exit, console) = scratch.driveTui("hi", terminal)
            assertEquals(EXIT_OK, exit, console.err.toString())
            assertTrue("glances 0" in terminal.output, terminal.output)
            assertTrue("1 glances" in terminal.output && "2 glances" in terminal.output, terminal.output)
        }

    /** A plugin waiting for approval asks in the UI; `y` stores the grant, so the next session loads it. */
    @Test
    fun theGrantDialogsYesStoresTheGrant() =
        withHome { root ->
            val scratch = Scratch(root)
            scratch.plugin("link", pluginFixture("surfaces"))
            assertEquals("false", scratch.listJson().row().text("loaded"))
            val terminal = DrivenTerminal("wants to load", keys("y"))
            val (exit, console) = scratch.driveTui(null, terminal)
            assertEquals(EXIT_OK, exit, console.err.toString())
            assertTrue("granted glance; it will load next session" in terminal.output, terminal.output)
            assertEquals("true", scratch.listJson().row().text("loaded"))
        }

    /** `/plugin new` without `--lang` asks for the language, then writes the package into the working folder. */
    @Test
    fun pluginNewAsksForTheLanguageAndWritesThePackage() =
        withHome { root ->
            val scratch = Scratch(root)
            val new = keys("/") + KeyEvent(KeyCode.Escape) + keys("plugin new acme") + KeyEvent(KeyCode.Enter)
            val terminal = DrivenTerminal("hello again", new + KeyEvent(KeyCode.Enter))
            val (exit, console) = scratch.driveTui("hi", terminal)
            assertEquals(EXIT_OK, exit, console.err.toString())
            assertTrue("scaffolded acme in" in terminal.output, terminal.output)
            assertTrue(SystemFileSystem.exists(Path(scratch.cwd, "acme", "Cargo.toml")))
        }
}
