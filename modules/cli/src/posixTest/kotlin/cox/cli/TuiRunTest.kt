package cox.cli

import cox.config.loadConfigFiles
import cox.config.userConfigPath
import cox.protocol.CoxJson
import cox.protocol.Presence
import cox.protocol.PresenceStatus
import cox.protocol.SessionId
import cox.store.testkit.withHome
import kotlinx.coroutines.runBlocking
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import tessera.core.Size
import tessera.terminal.Capabilities
import tessera.terminal.CursorPositionEvent
import tessera.terminal.Event
import tessera.terminal.HeadlessTerminal
import tessera.terminal.KeyCode
import tessera.terminal.KeyEvent
import tessera.terminal.Terminal
import tessera.terminal.TerminalOptions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private const val HELLO = """
[[turn]]
text = "hello again"
"""

/** Columns enough for every status segment, a plugin's included. */
private const val WIDE = 200

private val ctrlC: Event = KeyEvent(KeyCode.Char, "c", ctrl = true)

private fun keys(text: String): List<Event> = text.map { KeyEvent(KeyCode.Char, it.toString()) }

/**
 * A headless terminal driven by what the UI draws: every cursor query is answered, and once [trigger] has been drawn
 * and the turn has had a second to end, [then] is typed; after that `Ctrl+C` is pressed until the UI quits. A run
 * that never gets there ends after a deadline, so a broken UI fails the test instead of hanging it.
 */
private class DrivenTerminal(
    private val trigger: String,
    private val then: List<Event>,
    width: Int = DEFAULT_WIDTH,
) : Terminal {
    private val inner = HeadlessTerminal(width, quitWhenIdle = false)
    private val started = TimeSource.Monotonic.markNow()
    private var answered = 0
    private var seen: TimeSource.Monotonic.ValueTimeMark? = null
    private var typed = false
    private var lastPress = started

    var starts = 0
        private set

    val output: String get() = inner.output

    override val capabilities: Capabilities get() = inner.capabilities

    override val terminationRequested: Boolean get() = started.elapsedNow() > DEADLINE

    override fun size(): Size = inner.size()

    override fun start(options: TerminalOptions) {
        starts++
        inner.start(options)
    }

    override fun stop() = inner.stop()

    override fun write(text: String) = inner.write(text)

    override fun flush() = inner.flush()

    override fun suspendProcess() = inner.suspendProcess()

    override fun poll(timeoutMillis: Int): Event? {
        val queries = output.split(CURSOR_QUERY).size - 1
        if (queries > answered) {
            answered = queries
            inner.send(CursorPositionEvent(0, 0))
        }
        if (seen == null && trigger in output) seen = TimeSource.Monotonic.markNow()
        val settled = seen?.let { it.elapsedNow() > SETTLE } ?: false
        if (settled && !typed) {
            typed = true
            then.forEach { inner.send(it) }
        }
        return inner.poll(timeoutMillis) ?: pressCtrlC(settled && typed)
    }

    private fun pressCtrlC(ready: Boolean): Event? {
        if (!ready || lastPress.elapsedNow() < PRESS_GAP) return null
        lastPress = TimeSource.Monotonic.markNow()
        return ctrlC
    }

    private companion object {
        const val DEFAULT_WIDTH = 80
        const val CURSOR_QUERY = "\u001b[6n"
        val DEADLINE = 30.seconds
        val SETTLE = 1.seconds
        val PRESS_GAP = 0.2.seconds
    }
}

/** `cox` on a terminal: the UI on a scripted session in a scratch home, driven through a headless terminal. */
class TuiRunTest {
    private fun Scratch.run(
        prompt: String?,
        terminal: DrivenTerminal,
        config: String = "",
    ): Pair<Int, RecordingConsole> {
        write(Path(cwd, "scenario.toml"), HELLO)
        // No git in a test: the status line's poll would run the developer's git in the scratch folder.
        write(userConfigPath(home), "[tui]\ngit = false\n$config")
        val environment =
            mapOf(
                "COX_HOME" to home.toString(),
                "HOME" to home.toString(),
                "COX_PROVIDER" to "scripted",
                "COX_SCENARIO" to "scenario.toml",
                "TERM" to "xterm-256color",
            )
        val console = RecordingConsole()
        val loaded = loadConfigFiles(cwd, home, environment)
        val place = RunPlace(cwd, home, Host(console, environment, cwd))
        return runBlocking { runTui(TuiStart(prompt, null), loaded, place, terminal) } to console
    }

    @Test
    fun theFirstPromptRunsAsATurnAndCtrlCQuits() =
        withHome { root ->
            val terminal = DrivenTerminal("hello again", emptyList())
            val (exit, console) = Scratch(root).run("hi", terminal)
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
            val (exit, console) = Scratch(root).run("hi", terminal, "[budget]\nsession_usd = 20\n")
            assertEquals(EXIT_OK, exit, console.err.toString())
            assertTrue("\$0.00/20" in terminal.output, terminal.output)
        }

    /** `/clear` closes the session and the UI starts again on a fresh one. */
    @Test
    fun clearOpensAFreshSession() =
        withHome { root ->
            val clear = keys("/") + KeyEvent(KeyCode.Escape) + keys("clear") + KeyEvent(KeyCode.Enter)
            val terminal = DrivenTerminal("hello again", clear)
            val (exit, console) = Scratch(root).run("hi", terminal)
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
            val (exit, console) = scratch.run(null, terminal)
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
            val (exit, console) = Scratch(root).run("hi", terminal)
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
            val (exit, console) = Scratch(root).run("hi", terminal)
            assertEquals(EXIT_OK, exit, console.err.toString())
            assertEquals(3, terminal.starts, terminal.output)
            assertTrue("handoff (no summary: the summariser returned nothing): session" in terminal.output)
            assertTrue("Objective: ship it" in terminal.output, terminal.output)
        }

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
            val (exit, console) = scratch.run("hi", terminal)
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
            val (exit, console) = scratch.run(null, terminal)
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
            val (exit, console) = scratch.run("hi", terminal)
            assertEquals(EXIT_OK, exit, console.err.toString())
            assertTrue("scaffolded acme in" in terminal.output, terminal.output)
            assertTrue(SystemFileSystem.exists(Path(scratch.cwd, "acme", "Cargo.toml")))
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
