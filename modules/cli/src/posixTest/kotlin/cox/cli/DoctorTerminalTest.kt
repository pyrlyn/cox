package cox.cli

import cox.session.CheckResult
import cox.store.testkit.withHome
import kotlinx.io.files.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val COLUMNS = 100
private const val ROWS = 30

/** `cox doctor`'s terminal UI rows: the archive's `check_terminal` details and its keybinding conflicts test. */
class DoctorTerminalTest {
    private fun doctor(
        scratch: Scratch,
        tty: TtyProbe,
        environment: Map<String, String> = mapOf("TERM" to "xterm-kitty"),
    ): Map<String, Map<String, String>> {
        val console = RecordingConsole()
        val env = mapOf("COX_HOME" to scratch.home.toString(), "HOME" to scratch.home.toString()) + environment
        runBlockingTest {
            runCli(
                listOf("doctor", "--json"),
                Host(console, env, scratch.cwd, devices = Devices(terminal = TerminalDevices(tty = tty))),
            )
        }
        val rows = Json.parseToJsonElement(console.out.joinToString("\n")) as JsonArray
        return rows
            .map { row -> (row as JsonObject).mapValues { it.value.jsonPrimitive.content } }
            .associateBy { it.getValue("check") }
    }

    @Test
    fun theTerminalRowTellsTheSizeTheThemeAndWhatDecidedEachCapability() =
        withHome { root ->
            var askedBackground: Boolean? = null
            val tty =
                TtyProbe { background ->
                    askedBackground = background
                    TtyFacts(COLUMNS, ROWS, kittyKeyboard = true, osc22 = false, dark = false)
                }
            val detail = doctor(Scratch(root), tty).getValue("terminal").getValue("detail")
            assertEquals(true, askedBackground, "auto asks for the background")
            assertTrue(detail.startsWith("TERM=xterm-kitty, true colour unknown, size 100x30, "), detail)
            assertTrue("theme: auto → light (OSC 11 reply)" in detail, detail)
            assertTrue("kitty_keyboard=true (query)" in detail && "osc22=false (query)" in detail, detail)
            assertTrue("osc8=true (env)" in detail, detail)
        }

    @Test
    fun insideTmuxTheBackgroundIsNotAsked() =
        withHome { root ->
            var askedBackground: Boolean? = null
            val tty = TtyProbe { background -> null.also { askedBackground = background } }
            doctor(Scratch(root), tty, mapOf("TERM" to "screen", "TMUX" to "/tmp/tmux-1/default"))
            assertEquals(false, askedBackground)
        }

    @Test
    fun keybindingConflictsWarnAndNameBothActions() =
        withHome { root ->
            val scratch = Scratch(root)
            val ok = doctor(scratch, { null }).getValue("keybindings")
            assertEquals(CheckResult.OK to "no conflicts", ok["status"] to ok["detail"])
            scratch.write(Path(scratch.home, "keybindings.toml"), "send = \"ctrl+o\"\ntranscript = \"ctrl+o\"\n")
            val warn = doctor(scratch, { null }).getValue("keybindings")
            assertEquals(CheckResult.WARN, warn["status"])
            val detail = warn.getValue("detail")
            assertTrue("send" in detail && "transcript" in detail, detail)
            assertTrue(warn.getValue("fix").endsWith("keybindings.toml"), warn.getValue("fix"))
        }
}
