package cox.tui

import kotlin.test.Test
import kotlin.test.assertEquals

/** The archive's escape tests (term.rs). */
class TerminalEscapesTest {
    private val esc = "\u001b"
    private val st = "\u001b\\"
    private val bel = "\u0007"

    @Test
    fun notificationPicksTheSequenceAndStripsControls() {
        val osc9 = Caps(osc9 = true)
        val body = "rm -rf x$bel$esc]9;pwned$st"
        assertEquals("$esc]9;rm -rf x$bel$bel", TerminalEscapes.notification(osc9, false, "cox", body))
        assertEquals(
            "$esc]777;notify;cox;turn done$bel$bel",
            TerminalEscapes.notification(osc9, true, "cox", "turn done"),
        )
        assertEquals(bel, TerminalEscapes.notification(Caps(), false, "cox", "x"))
        assertEquals("OSC 9 + BEL", TerminalEscapes.notifyVia(osc9, vte = false))
        assertEquals("OSC 777 + BEL", TerminalEscapes.notifyVia(Caps(), vte = true))
        assertEquals("BEL", TerminalEscapes.notifyVia(Caps(), vte = false))
    }

    @Test
    fun pointerSetsTheCssShapeThroughOsc22() {
        assertEquals("$esc]22;pointer$st", TerminalEscapes.pointer("pointer"))
        assertEquals("$esc]22;text$st", TerminalEscapes.pointer("text"))
        assertEquals("$esc]22;default$st", TerminalEscapes.defaultPointer)
        assertEquals("$esc]22;ns-resize$st", TerminalEscapes.pointer("ns-resize"))
    }

    @Test
    fun copyPadsThePayloadLikeRfc4648() {
        // Empty, then one, two and three trailing bytes, which is where the padding differs.
        val vectors = listOf("" to "", "f" to "Zg==", "fo" to "Zm8=", "foo" to "Zm9v", "cell text" to "Y2VsbCB0ZXh0")
        for ((text, b64) in vectors) assertEquals("$esc]52;c;$b64$st", TerminalEscapes.copy(text))
    }

    @Test
    fun progressUsesTheConEmuNumbers() {
        assertEquals("$esc]9;4;3;0$st", TerminalEscapes.progress(Progress.Busy))
        assertEquals("$esc]9;4;0;0$st", TerminalEscapes.progress(Progress.Idle))
        assertEquals("$esc]9;4;4;0$st", TerminalEscapes.progress(Progress.Paused))
    }

    @Test
    fun vteIsReadFromTheEnvironment() {
        assertEquals(true, TerminalEscapes.isVte(mapOf("VTE_VERSION" to "7600")::get))
        assertEquals(false, TerminalEscapes.isVte(emptyMap<String, String>()::get))
    }
}
