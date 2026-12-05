package cox.cli

import cox.config.loadConfigFiles
import cox.config.userConfigPath
import kotlinx.coroutines.runBlocking
import kotlinx.io.files.Path
import tessera.core.Size
import tessera.terminal.Capabilities
import tessera.terminal.CursorPositionEvent
import tessera.terminal.Event
import tessera.terminal.HeadlessTerminal
import tessera.terminal.KeyCode
import tessera.terminal.KeyEvent
import tessera.terminal.Terminal
import tessera.terminal.TerminalOptions
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private const val HELLO = """
[[turn]]
text = "hello again"
"""

private val ctrlC: Event = KeyEvent(KeyCode.Char, "c", ctrl = true)

internal fun keys(text: String): List<Event> = text.map { KeyEvent(KeyCode.Char, it.toString()) }

/**
 * A headless terminal driven by what the UI draws: every cursor query is answered, and once [trigger] has been drawn
 * and the turn has had a second to end, [then] is typed; after that `Ctrl+C` is pressed until the UI quits. A run
 * that never gets there ends after a deadline, so a broken UI fails the test instead of hanging it.
 */
internal class DrivenTerminal(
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

/** `cox` on [terminal] in this scratch home: a scripted session, no git, and [config] after `[tui]`. */
internal fun Scratch.driveTui(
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
