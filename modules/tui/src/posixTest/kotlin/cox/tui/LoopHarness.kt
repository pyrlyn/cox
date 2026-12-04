package cox.tui

import kotlinx.coroutines.channels.Channel
import tessera.core.Buffer
import tessera.core.Canvas
import tessera.core.Position
import tessera.core.Rect
import tessera.terminal.CursorPositionEvent
import tessera.terminal.Event
import tessera.terminal.HeadlessTerminal
import tessera.terminal.KeyCode
import tessera.terminal.KeyEvent

/** A clock that moves [step] milliseconds each time it is read, so timeouts pass without sleeping. */
class SteppingClock(
    private val step: Long = 5,
) : () -> Long {
    private var now = 0L

    override fun invoke(): Long = now.also { now += step }
}

/** A [LoopApp] whose answers are scripted: [onPress] per typed character, [onTick] per tick number. */
class ScriptedApp(
    private val onPress: ScriptedApp.(String) -> List<TerminalEffect> = { emptyList() },
    private val onTick: ScriptedApp.(Int) -> List<TerminalEffect> = { emptyList() },
) : LoopApp<String> {
    val inputs = mutableListOf<LoopInput<String>>()
    private val finished = mutableListOf<Buffer>()
    private var ticks = 0

    /** Queues [lines] as one finished cell for the scrollback. */
    fun finish(vararg lines: String) {
        val buffer = Buffer(WIDTH, lines.size)
        val canvas = Canvas(buffer, Rect(0, 0, WIDTH, lines.size))
        lines.forEachIndexed { y, text -> canvas.text(0, y, text) }
        finished += buffer
    }

    override fun update(input: LoopInput<String>): List<TerminalEffect> {
        inputs += input
        return when {
            input is LoopInput.Tick -> onTick(++ticks)
            input is LoopInput.Press && input.key.ctrl && input.key.char == "c" -> listOf(TerminalEffect.Quit)
            input is LoopInput.Press -> onPress(input.key.char.orEmpty())
            else -> emptyList()
        }
    }

    override fun takeFinished(width: Int): List<Buffer> = finished.toList().also { finished.clear() }

    override fun view(frame: Buffer): Position? {
        Canvas(frame, Rect(0, 0, frame.width, frame.height)).text(0, 0, "live region")
        return null
    }

    private companion object {
        const val WIDTH = 20
    }
}

private const val TERMINAL_WIDTH = 80
private const val TERMINAL_HEIGHT = 24

/** Typing [c]. */
fun press(c: String): Event = KeyEvent(KeyCode.Char, c)

val ctrlC: Event = KeyEvent(KeyCode.Char, "c", ctrl = true)

/** A headless terminal that answers the inline screen's cursor query with [cursorRow] before any other input. */
fun headless(
    cursorRow: Int = 0,
    quitWhenIdle: Boolean = true,
): HeadlessTerminal {
    val terminal = HeadlessTerminal(TERMINAL_WIDTH, TERMINAL_HEIGHT, quitWhenIdle = quitWhenIdle)
    terminal.send(CursorPositionEvent(0, cursorRow))
    return terminal
}

/**
 * Runs [app] on [terminal] after queueing [events] and [messages]; with a terminal that quits when idle the run ends
 * when the events are used up (or the app quits). The terminal is returned for its output.
 */
fun runLoop(
    settings: LoopSettings,
    app: LoopApp<String>,
    events: List<Event>,
    messages: List<String> = emptyList(),
    terminal: HeadlessTerminal = headless(),
): HeadlessTerminal {
    events.forEach { terminal.send(it) }
    val inbox = Channel<String>(Channel.UNLIMITED)
    messages.forEach { inbox.trySend(it) }
    TuiLoop(terminal, settings, inbox, SteppingClock()).run(app)
    return terminal
}
