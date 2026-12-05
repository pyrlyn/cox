package cox.cli

import cox.protocol.CoxJson
import cox.protocol.Presence
import cox.protocol.PresenceStatus
import cox.protocol.SessionId
import cox.store.testkit.withHome
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import tessera.terminal.KeyCode
import tessera.terminal.KeyEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock

/** `cox` on a terminal: the UI on a scripted session in a scratch home, driven through a headless terminal. */
class TuiRunTest {
    @Test
    fun theFirstPromptRunsAsATurnAndCtrlCQuits() =
        withHome { root ->
            val terminal = DrivenTerminal("hello again", emptyList())
            val (exit, console) = Scratch(root).driveTui("hi", terminal)
            assertEquals(EXIT_OK, exit, console.err.toString())
            assertTrue("hello again" in terminal.output, terminal.output)
            // The probe, then the loop.
            assertEquals(2, terminal.starts)
        }

    /** The status row's cost is shown against the session budget the config sets, not a built-in one. */
    @Test
    fun theStatusRowShowsTheConfiguredBudget() =
        withHome { root ->
            val terminal = DrivenTerminal("hello again", emptyList())
            val (exit, console) = Scratch(root).driveTui("hi", terminal, "[budget]\nsession_usd = 20\n")
            assertEquals(EXIT_OK, exit, console.err.toString())
            assertTrue("\$0.00/20" in terminal.output, terminal.output)
        }

    /** `/clear` closes the session and the UI starts again on a fresh one. */
    @Test
    fun clearOpensAFreshSession() =
        withHome { root ->
            val clear = keys("/") + KeyEvent(KeyCode.Escape) + keys("clear") + KeyEvent(KeyCode.Enter)
            val terminal = DrivenTerminal("hello again", clear)
            val (exit, console) = Scratch(root).driveTui("hi", terminal)
            assertEquals(EXIT_OK, exit, console.err.toString())
            assertEquals(3, terminal.starts, terminal.output)
        }

    /** A sibling session's record in the home: the poll reads it and the status line counts it, waiting. */
    @Test
    fun aSiblingSessionOfTheFolderIsCountedOnTheStatusLine() =
        withHome { root ->
            val scratch = Scratch(root)
            val folder = SystemFileSystem.resolve(scratch.cwd).toString()
            val now = Clock.System.now().epochSeconds
            val sibling = Presence(SessionId.new(), 1, folder, folder, PresenceStatus.WAITING, 1, emptyList(), now)
            val record = CoxJson.encodeToString(Presence.serializer(), sibling)
            scratch.write(Path(scratch.home, "presence", "${sibling.session}.json"), record)
            // The screen writes only the cells that changed, and the row before has a `t` where `agent` ends.
            val counted = "1 agen"
            val terminal = DrivenTerminal(counted, emptyList())
            val (exit, console) = scratch.driveTui(null, terminal)
            assertEquals(EXIT_OK, exit, console.err.toString())
            assertTrue(counted in terminal.output, terminal.output)
            // The sibling's record is another process's: the UI leaves it where it was.
            assertTrue(SystemFileSystem.exists(Path(scratch.home, "presence", "${sibling.session}.json")))
        }

    /** `/fork` closes the session and the UI starts again on its child, which says whose child it is. */
    @Test
    fun forkOpensAChildOfTheSession() =
        withHome { root ->
            val fork = keys("/") + KeyEvent(KeyCode.Escape) + keys("fork") + KeyEvent(KeyCode.Enter)
            val terminal = DrivenTerminal("hello again", fork)
            val (exit, console) = Scratch(root).driveTui("hi", terminal)
            assertEquals(EXIT_OK, exit, console.err.toString())
            assertEquals(3, terminal.starts, terminal.output)
            assertTrue("fork at the latest turn: session" in terminal.output, terminal.output)
        }

    /** `/handoff` starts a child that carries the objective; with no summariser yet it says it has no summary. */
    @Test
    fun handoffOpensAChildWithTheObjective() =
        withHome { root ->
            val handoff = keys("/") + KeyEvent(KeyCode.Escape) + keys("handoff ship it") + KeyEvent(KeyCode.Enter)
            val terminal = DrivenTerminal("hello again", handoff)
            val (exit, console) = Scratch(root).driveTui("hi", terminal)
            assertEquals(EXIT_OK, exit, console.err.toString())
            assertEquals(3, terminal.starts, terminal.output)
            assertTrue("handoff (no summary: the summariser returned nothing): session" in terminal.output)
            assertTrue("Objective: ship it" in terminal.output, terminal.output)
        }

    /** The keymap's files come from the homes the line names; a binding cox does not know is a notice, not an error. */
    @Test
    fun theKeybindingFilesAreReadFromTheHomes() =
        withHome { root ->
            val scratch = Scratch(root)
            scratch.write(Path(scratch.home, "keybindings.toml"), "[keys]\nnot_an_action = \"ctrl+q\"\n")
            val claude = """{"bindings":[{"context":"Chat","bindings":{"ctrl+s":"chat:nothing"}}]}"""
            scratch.write(Path(scratch.home, ".claude", "keybindings.json"), claude)
            val (_, said) = loadKeymap(scratch.home, scratch.home.toString())
            assertTrue(said.any { "not_an_action" in it }, "$said")
            val (_, none) = loadKeymap(Path(root, "nowhere"), null)
            assertEquals(emptyList(), none)
        }
}
