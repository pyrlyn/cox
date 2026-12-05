package cox.cli

import cox.store.testkit.withHome
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A turn that reads a file the working folder lacks, so the tool call fails, then a closing turn. */
private const val READ_MISSING =
    "[[turn]]\ntool_calls = [{ name = \"read\", input = { path = \"missing.txt\" } }]\n\n[[turn]]\ntext = \"done\"\n"

/**
 * The K7 exit check in [plan.md](../../../../../../../docs/plan.md): the archive's example plugins work unchanged,
 * through the same `cox` lines the archive's own end-to-end tests ran, over a scratch home. Each test names the
 * archive test it repeats. The Claude Code setup has its own class, [K7ClaudeCodeSetupTest].
 */
class K7ExitCheckTest {
    // The archive's `plugins.rs::example_plugin_counts_failures_across_a_two_turn_headless_run` and
    // `plugin_example_go.rs::plugin_example_go`: install and grant, two headless runs, the kv count carried across
    // the processes, and the declared parts in `plugin list --json`.
    @Test
    fun theRustExampleCountsFailedToolCallsAcrossTwoHeadlessRuns() = countsFailuresAcrossRuns("example")

    @Test
    fun theGoExampleUnderWasiCountsFailedToolCallsAcrossTwoHeadlessRuns() = countsFailuresAcrossRuns("example-go")

    private fun countsFailuresAcrossRuns(id: String) =
        withHome { root ->
            val scratch = Scratch(root)
            assertEquals(EXIT_OK, scratch.plugin("install", pluginFixture(id), "--yes").exit)
            assertEquals(EXIT_OK, scratch.plugin("enable", id, "--yes").exit)
            val env = scratch.scripted(READ_MISSING)

            val first = scratch.cox(scratch.headless("read it"), env, realTime = true)
            assertEquals(EXIT_OK, first.exit, first.err.joinToString("\n"))
            val session = Json.parseToJsonElement(first.out.joinToString("\n")).jsonObject.text("session")
            val second = scratch.cox(scratch.headless("again") + listOf("--resume", session), env, realTime = true)
            assertEquals(EXIT_OK, second.exit, second.err.joinToString("\n"))

            // The headless surface also drops the UI parts with a notice; the archive read past it the same way.
            val counted = scratch.notices().filter { it.startsWith("plugin $id: failed tool calls") }
            assertEquals(listOf("plugin $id: failed tool calls: 1", "plugin $id: failed tool calls: 2"), counted)
            val row = scratch.listJson().row()
            assertEquals(listOf(id, "true"), listOf(row.text("id"), row.text("loaded")))
            val declared = row.getValue("declared").jsonObject
            assertEquals("[\"turn_started\"]", declared.getValue("events").toString())
            assertEquals("[\"PostToolUse\",\"PostToolUseFailure\"]", declared.getValue("hooks").toString())
            assertEquals("true", declared.text("kv"))
            val ui = declared.getValue("ui").jsonObject
            assertEquals(listOf("true", "true"), listOf(ui.text("status"), ui.text("commands")))
        }

    // The archive's `surfaces_example.rs::terminal_session_keeps_the_key_and_drops_the_desktop_parts`, at the command
    // line: the terminal keeps the key, the status slot and the command, and drops the desktop parts with one notice.
    // `TuiPluginsRunTest` drives the same package through the terminal UI, its `/glance:glance` and its key `g`.
    @Test
    fun theSurfacesExampleLoadsOnTheTerminalWithItsDesktopPartsDropped() =
        withHome { root ->
            val scratch = Scratch(root)
            val installed = scratch.plugin("install", pluginFixture("surfaces"), "--yes")
            assertEquals(EXIT_OK, installed.exit, installed.err.joinToString("\n"))

            val row = scratch.listJson().row()
            assertEquals(listOf("glance", "true"), listOf(row.text("id"), row.text("loaded")))
            val ran =
                scratch.cox(
                    scratch.headless("hi"),
                    scratch.scripted("[[turn]]\ntext = \"done\"\n"),
                    realTime = true,
                )
            assertEquals(EXIT_OK, ran.exit, ran.err.joinToString("\n"))
            assertEquals(emptyList(), scratch.notices().filter { it.startsWith("plugin glance") && "failed" in it })
        }

    // The archive's `plugins_jev.rs::doctor_names_the_plugin_that_serves_typesafe` and
    // `doctor_prices_jev_from_the_plugin_row`; the rest of that file is `JevRiskRunTest`, `JevRouteRunTest` and
    // `JevFailureRunTest`, over the same committed package.
    @Test
    fun theDoctorNamesThePluginThatServesTypesafeAndTheModelsItBrings() =
        withHome { root ->
            val scratch = Scratch(root)
            assertEquals(EXIT_OK, scratch.plugin("install", pluginFixture("jev"), "--yes").exit)

            val keyless = scratch.doctorRows()
            val keyed = scratch.doctorRows(mapOf("TYPESAFE_API_KEY" to JEV_KEY))

            val served = "served by the jev plugin"
            val missing = "$served; TYPESAFE_API_KEY is not set and keyring entry 'cox/typesafe' not found"
            assertEquals(listOf("warn", missing, "set TYPESAFE_API_KEY"), keyless.getValue("provider typesafe"))
            assertEquals(listOf("ok", "$served; key TYPESAFE_API_KEY found", ""), keyed.getValue("provider typesafe"))
            val jev = keyed.getValue("plugin jev")
            assertEquals(listOf("ok", "loaded; models from plugin:jev: jev-1.13.0, jev-latest"), jev.take(2))
        }

    // The archive's `doc_examples.rs::cursor_doc_commands_match_the_real_binary`: the install names the external
    // agent's grant line, and the plugin is enabled.
    @Test
    fun theCursorPackageInstallsWithItsExternalAgentGrant() =
        withHome { root ->
            val scratch = Scratch(root)
            val installed = scratch.plugin("install", pluginFixture("cursor"), "--yes")

            assertEquals(EXIT_OK, installed.exit, installed.err.joinToString("\n"))
            val said = installed.out.joinToString("\n")
            assertTrue("agent:cursor agent acp key=CURSOR_API_KEY" in said, said)
            assertTrue("plugin cursor enabled" in said, said)
        }

    // The archive's `docs/plugins.md` §Cloud agents: the grant line names the backend, its host and its key.
    @Test
    fun theCursorCloudPackageInstallsWithItsCloudAgentGrant() =
        withHome { root ->
            val scratch = Scratch(root)
            val installed = scratch.plugin("install", pluginFixture("cursor-cloud"), "--yes")

            assertEquals(EXIT_OK, installed.exit, installed.err.joinToString("\n"))
            val said = installed.out.joinToString("\n")
            assertTrue("cloud-agent:cursor-cloud cursor host=api.cursor.com key=CURSOR_API_KEY" in said, said)
        }
}

/** The environment of a headless run on the scripted provider over [turns]. */
internal fun Scratch.scripted(turns: String): Map<String, String> {
    val scenario = Path(home, "scenario.toml")
    write(scenario, turns)
    return mapOf("COX_PROVIDER" to "scripted", "COX_SCENARIO" to scenario.toString())
}

/** A headless `cox run -p` line in the working folder, answered as JSON. */
internal fun Scratch.headless(prompt: String): List<String> =
    listOf("--cwd", cwd.toString(), "run", "-p", prompt, "--output-format", "json")

/** Whether the working folder holds [name]. */
internal fun Scratch.holds(name: String): Boolean = SystemFileSystem.exists(Path(cwd, name))

/** `cox doctor --json` by check name: its status, detail and fix. */
internal fun Scratch.doctorRows(environment: Map<String, String> = emptyMap()): Map<String, List<String>> =
    Json
        .parseToJsonElement(cox(listOf("doctor", "--json"), environment).out.joinToString("\n"))
        .jsonArray
        .map { it.jsonObject }
        .associate { it.text("check") to listOf(it.text("status"), it.text("detail"), it.text("fix")) }
