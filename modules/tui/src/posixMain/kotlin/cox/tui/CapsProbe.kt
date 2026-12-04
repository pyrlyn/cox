package cox.tui

import tessera.terminal.Terminal
import tessera.terminal.TerminalOptions
import tessera.terminal.TerminalReplyEvent

/** Sends [CapsQuery.PROBE] to a real terminal and reads the answers within a budget of its own. */
public object CapsProbe {
    /**
     * How long the probe waits before it keeps the guess: short enough that a terminal that never answers (or a
     * pipe that looks like one) does not delay startup.
     */
    public const val TIMEOUT_MILLIS: Long = 100

    /**
     * Starts [terminal] in raw mode with nothing else switched on, asks, and stops it again, so the loop can start it
     * afterwards with the keyboard flags the answer allows. Keys typed meanwhile are dropped. Only a caller that owns
     * the terminal may probe: the answers arrive as input. With [background] (`tui.theme = "auto"`) the terminal is
     * also asked for its background colour, within the same budget.
     */
    public fun query(
        terminal: Terminal,
        background: Boolean = false,
        timeoutMillis: Long = TIMEOUT_MILLIS,
        clock: () -> Long = monotonicMillis(),
    ): Queried {
        terminal.start(TerminalOptions(alternateScreen = false, bracketedPaste = false))
        try {
            terminal.write(CapsQuery.probe(background))
            terminal.flush()
            val deadline = clock() + timeoutMillis
            val replies = mutableListOf<String>()
            var answer = CapsQuery.read(replies)
            while (!answer.second && clock() < deadline) {
                val event = terminal.poll((deadline - clock()).coerceAtLeast(0).toInt())
                if (event is TerminalReplyEvent) {
                    replies += event.sequence
                    answer = CapsQuery.read(replies)
                }
            }
            return answer.first
        } finally {
            terminal.stop()
        }
    }
}
