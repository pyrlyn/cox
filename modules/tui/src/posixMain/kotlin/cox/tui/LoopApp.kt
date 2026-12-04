package cox.tui

import tessera.core.Buffer
import tessera.core.Position
import tessera.terminal.Hyperlinks
import tessera.terminal.MouseEvent

/** What the loop hands the UI: input, the animation tick, and messages from outside (session events, answers). */
public sealed interface LoopInput<out M> {
    public data class Press(
        val key: Key,
    ) : LoopInput<Nothing>

    public data class Paste(
        val text: String,
    ) : LoopInput<Nothing>

    public data class Focus(
        val focused: Boolean,
    ) : LoopInput<Nothing>

    public data class Mouse(
        val event: MouseEvent,
    ) : LoopInput<Nothing>

    /** The live region was rebuilt for a new terminal size. */
    public data class Resize(
        val width: Int,
        val height: Int,
    ) : LoopInput<Nothing>

    /** The animation clock, every [LoopSettings.tickMillis]. */
    public data object Tick : LoopInput<Nothing>

    public data class Message<M>(
        val message: M,
    ) : LoopInput<M>
}

/** What the UI asks of the terminal beside drawing; the loop writes it only where [Caps] says the terminal can. */
public sealed interface TerminalEffect {
    /** OSC 52: put [text] on the clipboard. */
    public data class Copy(
        val text: String,
    ) : TerminalEffect

    /** OSC 9;4: show where the turn is on the tab. */
    public data class ShowProgress(
        val progress: Progress,
    ) : TerminalEffect

    /** OSC 22: the mouse pointer's CSS shape. */
    public data class Pointer(
        val css: String,
    ) : TerminalEffect

    /** A desktop notification and a bell. */
    public data class Notify(
        val title: String,
        val body: String,
    ) : TerminalEffect

    /** Leave the UI; the loop restores the terminal. */
    public data object Quit : TerminalEffect
}

/** Rows for the terminal, and the OSC 8 targets of their linked cells; `null` links nothing. */
public class Linked(
    public val rows: Buffer,
    public val links: Hyperlinks? = null,
)

/** The UI the loop runs: an update function over [LoopInput], the finished lines, and the live region's view. */
public interface LoopApp<M> {
    public fun update(input: LoopInput<M>): List<TerminalEffect>

    /** Finished lines for the scrollback, each taken once, drawn [width] columns wide, with their links. */
    public fun takeFinished(width: Int): List<Linked> = emptyList()

    /** Draws the live region into [frame]; the cursor, or `null` to hide it. */
    public fun view(frame: Buffer): Position?

    /** The OSC 8 targets of the frame [view] drew last; the loop writes them only where the terminal links. */
    public fun links(): Hyperlinks? = null
}

/**
 * How the loop sets the terminal up. [mouse] is `tui.mouse`, the only switch: a terminal that never asked for mouse
 * reports keeps its own text selection. [vte] picks OSC 777 notifications ([TerminalEscapes.isVte]).
 */
public data class LoopSettings(
    val caps: Caps,
    val mouse: Boolean,
    val vte: Boolean = false,
    val pollMillis: Int = POLL_MILLIS,
    val tickMillis: Long = TICK_MILLIS,
) {
    public companion object {
        /**
         * tessera's terminal blocks in `poll` with no wake-up from another thread, so the loop polls briefly and
         * drains its message channel on every pass.
         */
        public const val POLL_MILLIS: Int = 20

        /** The animation clock of the spinners and the elapsed times. */
        public const val TICK_MILLIS: Long = 100
    }
}
