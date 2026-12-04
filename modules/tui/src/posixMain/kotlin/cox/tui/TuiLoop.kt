package cox.tui

import kotlinx.coroutines.channels.ReceiveChannel
import tessera.core.Buffer
import tessera.core.Size
import tessera.terminal.Event
import tessera.terminal.FocusEvent
import tessera.terminal.InlineScreen
import tessera.terminal.KeyEvent
import tessera.terminal.MouseEvent
import tessera.terminal.MouseMode
import tessera.terminal.PasteEvent
import tessera.terminal.ResizeEvent
import tessera.terminal.Terminal
import tessera.terminal.TerminalOptions

/**
 * The terminal loop: a live region at the bottom of the main screen (tessera's inline mode), finished lines printed
 * above it into the terminal's own scrollback, input, a tick and outside messages folded through the [LoopApp], and
 * the terminal put back however the loop ends.
 */
public class TuiLoop<M>(
    private val terminal: Terminal,
    private val settings: LoopSettings,
    private val inbox: ReceiveChannel<M>,
    private val clock: () -> Long = monotonicMillis(),
) {
    private val caps = settings.caps

    // A pointer shape is put back only where this run could have set one.
    private val pointer = caps.osc22 && settings.mouse

    /** Runs [app] until it asks to quit or the process is told to stop. */
    public fun run(app: LoopApp<M>) {
        terminal.start(options())
        val screen = InlineScreen(terminal, { size -> regionRows(size) }, clock)
        try {
            screen.start()
            var tick = clock() + settings.tickMillis
            var quit = false
            while (!quit && !terminal.terminationRequested) {
                val inputs = listOfNotNull(screen.poll(settings.pollMillis)?.let { toInput(it, screen) }) + drain()
                val ticked = clock() >= tick
                if (ticked) tick = clock() + settings.tickMillis
                quit = (if (ticked) inputs + LoopInput.Tick else inputs).any { perform(app.update(it)) }
                if (!quit && !screen.settling) redraw(screen, app)
            }
        } finally {
            restore(screen)
        }
    }

    private fun options(): TerminalOptions =
        TerminalOptions(
            alternateScreen = false,
            // Hover is what changes the pointer shape, so movement is reported too.
            mouse = if (settings.mouse) MouseMode.Motion else MouseMode.Off,
            bracketedPaste = true,
            focusEvents = caps.focus,
            kittyKeyboardFlags = if (caps.kittyKeyboard) TerminalEscapes.KITTY_FLAGS else 0,
        )

    private fun drain(): List<LoopInput<M>> =
        generateSequence { inbox.tryReceive().getOrNull() }.map { LoopInput.Message(it) }.toList()

    private fun toInput(
        event: Event,
        screen: InlineScreen,
    ): LoopInput<M>? =
        when (event) {
            is KeyEvent -> event.toKey()?.let { LoopInput.Press(it) }

            is PasteEvent -> LoopInput.Paste(event.text)

            is FocusEvent -> LoopInput.Focus(event.focused)

            // The terminal counts rows from the top of the screen; the UI draws, and so hit-tests, in its region's.
            is MouseEvent -> LoopInput.Mouse(event.copy(y = event.y - screen.area.y))

            is ResizeEvent -> LoopInput.Resize(event.width, event.height)

            else -> null
        }

    /** Writes what the terminal can show of [effects]; `true` when one of them is [TerminalEffect.Quit]. */
    private fun perform(effects: List<TerminalEffect>): Boolean {
        for (effect in effects) {
            val bytes =
                when (effect) {
                    is TerminalEffect.Copy -> {
                        TerminalEscapes.copy(effect.text).takeIf { caps.osc52 }
                    }

                    is TerminalEffect.ShowProgress -> {
                        TerminalEscapes.progress(effect.progress).takeIf { caps.osc94 }
                    }

                    is TerminalEffect.Pointer -> {
                        TerminalEscapes.pointer(effect.css).takeIf { pointer }
                    }

                    is TerminalEffect.Notify -> {
                        TerminalEscapes.notification(caps, settings.vte, effect.title, effect.body)
                    }

                    TerminalEffect.Quit -> {
                        null
                    }
                }
            bytes?.let(terminal::write)
        }
        terminal.flush()
        return TerminalEffect.Quit in effects
    }

    private fun redraw(
        screen: InlineScreen,
        app: LoopApp<M>,
    ) {
        app.takeFinished(screen.size.width).forEach { screen.insertAbove(it.rows, it.links.takeIf { caps.osc8 }) }
        val frame = Buffer(screen.size.width, screen.size.height)
        val cursor = app.view(frame)
        screen.draw(frame, cursor, app.links().takeIf { caps.osc8 })
    }

    /** Leaves the terminal usable whatever happened; tessera's `stop` pops the keyboard flags and the modes. */
    private fun restore(screen: InlineScreen) {
        // A quit mid-turn must not leave the tab spinning or the pointer changed.
        if (caps.osc94) terminal.write(TerminalEscapes.progress(Progress.Idle))
        if (pointer) terminal.write(TerminalEscapes.defaultPointer)
        terminal.flush()
        screen.stop()
        terminal.stop()
    }

    public companion object {
        /** The live region's rows: 15, or two fewer than a short terminal's height so some scrollback stays. */
        public const val REGION_ROWS: Int = 15

        private const val KEPT_ROWS = 2

        public fun regionRows(size: Size): Int = minOf(REGION_ROWS, size.height - KEPT_ROWS).coerceAtLeast(1)
    }
}
