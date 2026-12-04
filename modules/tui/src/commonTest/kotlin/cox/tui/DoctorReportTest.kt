package cox.tui

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val COLUMNS = 120
private const val ROWS = 40

/** `cox doctor`'s terminal and keybinding rows, from the archive's `check_terminal` and `check_keybindings`. */
class DoctorReportTest {
    private val kitty = { name: String -> if (name == "KITTY_WINDOW_ID") "1" else null }

    @Test
    fun eachCapabilitySaysWhatDecidedIt() {
        val details =
            DoctorReport.terminal(
                kitty,
                TuiSettings(caps = mapOf("osc8" to false)),
                Queried(kittyKeyboard = true, osc22 = false, dark = false),
                COLUMNS to ROWS,
            )
        assertEquals("size 120x40", details[0])
        assertEquals("theme: auto → light (OSC 11 reply)", details[1])
        val caps = details[2]
        assertTrue("truecolor=true (env)" in caps, caps)
        assertTrue("kitty_keyboard=true (query)" in caps, caps)
        assertTrue("osc22=false (query)" in caps, caps)
        assertTrue("osc8=false (config)" in caps, caps)
        assertEquals("notify via OSC 9 + BEL", details[3])
    }

    @Test
    fun withoutATerminalTheGuessStandsAndAutoIsDark() {
        val details = DoctorReport.terminal({ null }, TuiSettings(), queried = null, size = null)
        assertEquals("theme: auto → dark (no OSC 11 reply)", details[0])
        assertTrue(details[1].split(", ").all { it.endsWith("(env)") }, details[1])
        assertEquals("theme: light", DoctorReport.terminal({ null }, TuiSettings(theme = "light"), null, null)[0])
    }

    @Test
    fun keybindingProblemsNameBothActionsOfAClash() {
        val clean = KeymapLoader.load(null, emptyList())
        assertEquals(emptyList(), DoctorReport.keybindings(clean, emptyList()))
        val file = JsonObject(mapOf("send" to JsonPrimitive("ctrl+o"), "transcript" to JsonPrimitive("ctrl+o")))
        val clash = KeymapLoader.load(Result.success(file), emptyList())
        val problems = DoctorReport.keybindings(clash, listOf("skipped one"))
        assertEquals("skipped one", problems.first())
        assertTrue(problems.any { "send" in it && "transcript" in it }, "$problems")
    }
}
