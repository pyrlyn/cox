package cox.tui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The archive's capability tests (term.rs); anything a case does not list reads as unset. */
class CapsTest {
    private fun capsFrom(vararg vars: Pair<String, String>): Caps = Caps.detect(vars.toMap()::get)

    /** Every protocol a modern terminal speaks; the cases below say what differs. */
    private val full =
        Caps(
            truecolor = true,
            kittyKeyboard = true,
            osc8 = true,
            osc52 = true,
            osc9 = true,
            osc94 = true,
            osc22 = true,
            focus = true,
            images = true,
        )

    private val plain = Caps(focus = true)

    @Test
    fun tableOfTwelveEnvironments() {
        val truecolor = "COLORTERM" to "truecolor"
        val xterm = "TERM" to "xterm-256color"
        val cases =
            listOf(
                Triple("Ghostty", listOf("TERM_PROGRAM" to "ghostty", "TERM" to "xterm-ghostty", truecolor), full),
                Triple("Kitty", listOf("KITTY_WINDOW_ID" to "1", "TERM" to "xterm-kitty", truecolor), full),
                Triple("WezTerm", listOf("TERM_PROGRAM" to "WezTerm", xterm, truecolor), full.copy(osc22 = false)),
                Triple(
                    "iTerm2",
                    listOf("TERM_PROGRAM" to "iTerm.app", xterm, truecolor),
                    full.copy(kittyKeyboard = false, osc94 = false, osc22 = false),
                ),
                Triple("Terminal.app", listOf("TERM_PROGRAM" to "Apple_Terminal", xterm), plain),
                Triple(
                    "Alacritty",
                    listOf("TERM" to "alacritty", truecolor),
                    plain.copy(truecolor = true, osc8 = true, osc52 = true, osc9 = true),
                ),
                Triple(
                    "Windows Terminal",
                    listOf("WT_SESSION" to "guid", xterm, truecolor),
                    plain.copy(truecolor = true, osc8 = true, osc52 = true, osc9 = true, osc94 = true),
                ),
                Triple(
                    "VS Code",
                    listOf("TERM_PROGRAM" to "vscode", xterm, truecolor),
                    plain.copy(truecolor = true, osc8 = true, osc52 = true, osc9 = true),
                ),
                Triple("foot", listOf("TERM" to "foot", truecolor), full),
                Triple(
                    "tmux-inside-Ghostty",
                    listOf(
                        "TMUX" to "/tmp/tmux-1000/default,1234,0",
                        "TERM_PROGRAM" to "ghostty",
                        "TERM" to "tmux-256color",
                        truecolor,
                    ),
                    // tmux forwards everything but the keyboard protocol query, which would hang or mislead.
                    full.copy(kittyKeyboard = false, osc22 = false, insideTmux = true),
                ),
                Triple("SSH", listOf("SSH_TTY" to "/dev/ttys001", xterm), plain.copy(insideSsh = true)),
                Triple(
                    "NO_COLOR",
                    listOf("NO_COLOR" to "1", "TERM_PROGRAM" to "ghostty", "TERM" to "xterm-ghostty", truecolor),
                    // NO_COLOR beats every colour signal but leaves the protocols that are not colour alone.
                    full.copy(truecolor = false),
                ),
            )
        val wrong = cases.filter { (_, vars, want) -> Caps.detect(vars.toMap()::get) != want }.map { it.first }
        assertEquals(emptyList(), wrong)
    }

    @Test
    fun overridesWinOverDetectionAndIgnoreUnknownKeys() {
        val caps = capsFrom("TERM_PROGRAM" to "ghostty", "COLORTERM" to "truecolor")
        assertTrue(caps.osc8)
        val applied = caps.apply(mapOf("osc8" to false, "made_up" to true))
        assertFalse(applied.osc8, "osc8 = false overrides the detected true")
        assertTrue(applied.truecolor, "an untouched field keeps its detected value")
        assertEquals(caps.copy(osc94 = false), caps.apply(mapOf("osc9_4" to false)))
    }

    @Test
    fun fieldsUseTheConfigNames() {
        val names = Caps().fields().map { it.first }
        assertEquals(
            listOf(
                "truecolor",
                "kitty_keyboard",
                "osc8",
                "osc52",
                "osc9",
                "osc9_4",
                "osc22",
                "focus",
                "images",
                "inside_tmux",
                "inside_ssh",
            ),
            names,
        )
        assertEquals(full, Caps().apply(full.fields().toMap()))
    }

    @Test
    fun osc22OnlyWhereTheTerminalDrawsIt() {
        listOf("TERM_PROGRAM" to "ghostty", "KITTY_WINDOW_ID" to "1", "TERM" to "foot").forEach {
            assertTrue(capsFrom(it).osc22, it.toString())
        }
        assertFalse(capsFrom("TERM_PROGRAM" to "WezTerm").osc22)
        assertFalse(capsFrom("TERM_PROGRAM" to "Apple_Terminal").osc22)
        assertFalse(capsFrom("TERM_PROGRAM" to "ghostty", "TMUX" to "/tmp/t,1,0").osc22)
        assertFalse(capsFrom().osc22)
    }

    @Test
    fun theQueryDecidesWhatTheAnswersSay() {
        val da1 = "\u001b[?62;c"
        assertEquals(
            Queried(kittyKeyboard = false, osc22 = true) to true,
            CapsQuery.read(listOf("\u001b]22;1\u001b\\", da1)),
        )
        assertEquals(Queried(osc22 = true) to false, CapsQuery.read(listOf("\u001b]22;1\u0007")))
        assertEquals(Queried(osc22 = false) to false, CapsQuery.read(listOf("\u001b]22;0\u001b\\")))
        // Only the device attributes came back: neither question is supported.
        assertEquals(Queried(false, false) to true, CapsQuery.read(listOf("\u001b[?62;4c")))
        assertEquals(Queried(true, false) to true, CapsQuery.read(listOf("\u001b[?1u", da1)))
        // Nothing yet: the guess stands.
        assertEquals(Queried() to false, CapsQuery.read(emptyList()))
        val guessed = Caps(kittyKeyboard = true, osc22 = true)
        assertEquals(guessed, Queried().applyTo(guessed))
        assertEquals(Caps(), Queried(false, false).applyTo(guessed))
    }
}
