package cox.tui

import tessera.terminal.HeadlessTerminal
import tessera.terminal.TerminalReplyEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CapsProbeTest {
    @Test
    fun theAnswersDecideAndTheTerminalIsLeftStopped() {
        val terminal = HeadlessTerminal(quitWhenIdle = false)
        terminal.send(
            TerminalReplyEvent("\u001b]22;1\u001b\\"),
            TerminalReplyEvent("\u001b[?1u"),
            TerminalReplyEvent("\u001b[?62;c"),
        )
        assertEquals(Queried(kittyKeyboard = true, osc22 = true), CapsProbe.query(terminal, clock = SteppingClock()))
        assertTrue(terminal.output.contains(CapsQuery.PROBE))
        assertFalse(terminal.started)
        assertFalse("\u001b[?2004h" in terminal.output, "the probe switches nothing else on")
    }

    @Test
    fun autoAsksForTheBackgroundInTheSameRoundTrip() {
        val terminal = HeadlessTerminal(quitWhenIdle = false)
        terminal.send(
            TerminalReplyEvent("\u001b]11;rgb:fdfd/f6f6/e3e3\u001b\\"),
            TerminalReplyEvent("\u001b[?62;c"),
        )
        val queried = CapsProbe.query(terminal, background = true, clock = SteppingClock())
        assertEquals(false, queried.dark, "a light background")
        assertTrue(terminal.output.contains(CapsQuery.probe(background = true)))
        assertFalse(terminal.started)
    }

    @Test
    fun aSilentTerminalKeepsTheGuess() {
        val terminal = HeadlessTerminal(quitWhenIdle = false)
        assertEquals(Queried(), CapsProbe.query(terminal, clock = SteppingClock()))
        assertFalse(terminal.started)
    }
}
