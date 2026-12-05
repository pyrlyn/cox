package cox.cli

import cox.session.CheckResult
import cox.store.testkit.withHome
import kotlinx.io.files.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.OsFamily
import kotlin.native.Platform
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// The terminal UI's rows exist where the UI runs: not on Windows yet.
@OptIn(ExperimentalNativeApi::class)
private val UI_ROWS = if (Platform.osFamily == OsFamily.WINDOWS) emptyList() else listOf("keybindings")

// Plugins do not run on Windows until kwa builds there, and the doctor says so; elsewhere none are discovered here.
@OptIn(ExperimentalNativeApi::class)
private val PLUGIN_ROWS = if (Platform.osFamily == OsFamily.WINDOWS) listOf("plugins") else emptyList()

private fun Ran.rows(): List<Map<String, String>> =
    (Json.parseToJsonElement(out.joinToString("\n")) as JsonArray).map { row ->
        (row as JsonObject).mapValues { it.value.jsonPrimitive.content }
    }

/** `cox doctor`, from the archive's `doctor.rs`: the rows this build has, their output and the exit code. */
class DoctorCommandTest {
    @Test
    fun theJsonRowsComeInTheArchivesOrderAndAFailExitsOne() =
        withHome { root ->
            val scratch = Scratch(root)
            scratch.write(
                Path(scratch.cwd, ".mcp.json"),
                """{"mcpServers":{"web":{"type":"http","url":"https://example.invalid"}}}""",
            )
            val ran = scratch.cox("doctor", "--json", environment = mapOf("TERM" to "xterm"))
            val rows = ran.rows()
            assertEquals(
                listOf(
                    "COX_HOME writable",
                    "db",
                    "API keys",
                    "sandbox",
                    "git",
                    "terminal",
                    "voice",
                ) + UI_ROWS + listOf("mcp sandbox") + PLUGIN_ROWS + listOf("mcp auth web"),
                rows.map { it.getValue("check") },
            )
            val byCheck = rows.associateBy { it.getValue("check") }
            assertEquals(CheckResult.OK, byCheck.getValue("COX_HOME writable")["status"])
            assertEquals(CheckResult.OK, byCheck.getValue("db")["status"])
            // No key in the line's environment, and the keyring is never asked.
            assertEquals(CheckResult.FAIL, byCheck.getValue("API keys")["status"])
            // No terminal in a test: the UI's details are the environment's guess and an unanswered `auto`.
            val terminal = byCheck.getValue("terminal").getValue("detail")
            assertTrue(terminal.startsWith("TERM=xterm, true colour unknown"), terminal)
            if (UI_ROWS.isNotEmpty()) assertTrue("theme: auto → dark (no OSC 11 reply)" in terminal, terminal)
            assertEquals("none", byCheck.getValue("mcp auth web")["detail"])
            assertEquals(EXIT_FAILURE, ran.exit)
        }

    @Test
    fun aKeyInTheEnvironmentPassesAndTheExitFollowsTheRows() =
        withHome { root ->
            val ran =
                Scratch(
                    root,
                ).cox("doctor", "--json", environment = mapOf("ANTHROPIC_API_KEY" to "not-a-real-key"))
            val rows = ran.rows()
            assertEquals(CheckResult.OK, rows.single { it["check"] == "API keys" }["status"])
            val failed = rows.any { it["status"] == CheckResult.FAIL }
            assertEquals(if (failed) EXIT_FAILURE else EXIT_OK, ran.exit)
        }

    @Test
    fun theHumanOutputHasAFixLineUnlessTheRowPassed() {
        val console = RecordingConsole()
        human(CheckResult.ok("db", "fine"), console)
        human(CheckResult.warn("terminal", "TERM not set", "set TERM"), console)
        human(CheckResult.fail("API keys", "missing", "set it"), console)
        assertEquals(
            listOf("db: ✓ fine", "terminal: ⚠ TERM not set", "  fix: set TERM", "API keys: ✗ missing", "  fix: set it"),
            console.out,
        )
    }
}
