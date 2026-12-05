package cox.cli

import cox.protocol.GrantScope
import cox.store.plugins
import cox.store.testkit.withHome
import cox.store.testkit.withStore
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** `cox plugin` list, install, enable, link and doctor, from the archive's `tests/it/plugin_cli.rs`. */
class PluginCommandTest {
    @Test
    fun listReportsDiscoveredPluginsWithoutRunningThem() =
        withHome { root ->
            val scratch = Scratch(root)
            scratch.repository()
            // Not a module at all: listing never compiles or runs one, a project plugin's least of all.
            scratch.writePlugin(Path(scratch.cwd, ".cox", "plugins", "trap"), "trap")

            val listed = scratch.listJson()

            val row = listed.row()
            assertEquals("trap", row.text("id"))
            assertEquals("project", row.text("source"))
            assertEquals("discovered", row.text("state"))
            assertEquals("needs_approval", row.text("grant"))
            assertEquals(JsonPrimitive(false), row["loaded"])
            assertEquals(JsonArray(emptyList()), listed["notices"])
        }

    @Test
    fun listShowsTheSurfacesAPluginLoadsOn() =
        withHome { root ->
            val scratch = Scratch(root)
            scratch.installed("everywhere")
            val desk = scratch.source("desk")
            scratch.writePlugin(desk, "desk")
            scratch.write(
                Path(desk, "plugin.toml"),
                manifest("desk").replace("api = 1", "api = 1\nsurfaces = [\"desktop\"]"),
            )
            scratch.plugin("install", desk.toString(), "--yes")

            val rows =
                scratch
                    .listJson()
                    .getValue("plugins")
                    .jsonArray
                    .associateBy { it.jsonObject.text("id") }

            val surfaces = { id: String -> rows.getValue(id).jsonObject.getValue("surfaces") }
            assertEquals(Json.parseToJsonElement("""["terminal","desktop","headless","acp"]"""), surfaces("everywhere"))
            assertEquals(Json.parseToJsonElement("""["desktop"]"""), surfaces("desk"))
            val text = scratch.plugin("list").out.joinToString("\n")
            assertTrue("surfaces desktop)" in text, text)
            assertTrue("surfaces terminal+desktop+headless+acp" in text, text)
        }

    @Test
    fun installAloneDeclinesThenEnableGrantsAndDisableTurnsItOff() =
        withHome { root ->
            val scratch = Scratch(root)
            val src = scratch.source("src")
            scratch.writePlugin(src, "demo")

            // No `--yes` and no stdin: the prompt reads its end and declines, but the files and `current` land.
            val install = scratch.plugin("install", src.toString())
            assertEquals(EXIT_OK, install.exit)
            assertTrue(install.out.last() == "plugin demo not enabled", install.out.toString())
            assertEquals(listOf("grant demo these capabilities? [y/N] "), install.err)
            assertEquals("needs_approval", scratch.listJson().row().text("grant"))

            assertEquals(EXIT_OK, scratch.plugin("enable", "demo", "--yes").exit)
            assertEquals("granted", scratch.listJson().row().text("grant"))
            val text = scratch.plugin("list").out.joinToString("\n")
            assertTrue("loaded" in text && "not loaded" !in text, text)
            assertEquals(listOf("plugin demo is already granted"), scratch.plugin("enable", "demo").out)

            assertEquals(listOf("plugin demo disabled"), scratch.plugin("disable", "demo").out)
            assertEquals("disabled", scratch.listJson().row().text("grant"))
            assertTrue("not loaded" in scratch.plugin("list").out.joinToString("\n"))
        }

    @Test
    fun aYesOnStdinGrantsAndTheCapabilitiesAreListedInWords() =
        withHome { root ->
            val scratch = Scratch(root)
            val src = scratch.source("src")
            scratch.writePlugin(src, "demo")
            scratch.write(Path(src, "plugin.toml"), manifest("demo") + "\n[capabilities]\nkv = true\n")

            val ran = scratch.cox(listOf("plugin", "install", src.toString()), stdin = listOf("y"))

            assertEquals(
                listOf("Demo (0.1.0)", "  asks to be able to:", "    - kv", "plugin demo enabled"),
                ran.out.drop(1),
            )
            assertEquals("granted", scratch.listJson().row().text("grant"))
        }

    @Test
    fun aProjectPluginNeedsAProjectGrantForItsOwnRoot() =
        withHome { root ->
            val scratch = Scratch(root)
            scratch.repository()
            scratch.writePlugin(Path(scratch.cwd, ".cox", "plugins", "proj"), "proj")

            val without = scratch.plugin("enable", "proj", "--yes")
            assertEquals(listOf("plugin proj not found (pass --project to grant a project plugin)"), without.out)
            assertEquals("needs_approval", scratch.listJson().row().text("grant"))

            assertEquals(EXIT_OK, scratch.plugin("enable", "proj", "--project", "--yes").exit)
            assertEquals("granted", scratch.listJson().row().text("grant"))

            val other = Scratch(Path(root, "other"))
            other.repository()
            other.writePlugin(Path(other.cwd, ".cox", "plugins", "proj"), "proj")
            val elsewhere =
                other.cox(
                    listOf("plugin", "list", "--json"),
                    environment =
                        mapOf("COX_HOME" to "${scratch.home}"),
                )
            val row = Json.parseToJsonElement(elsewhere.out.joinToString("\n")).jsonObject.row()
            assertEquals("needs_approval", row.text("grant"), "a project grant does not cover another repository")
        }

    @Test
    fun aLinkedPluginIsReadInPlaceSurvivesARebuildAndReasksOnWidening() =
        withHome { root ->
            val scratch = Scratch(root)
            val src = scratch.source("dev")
            scratch.writePlugin(src, "demo")

            assertEquals(EXIT_OK, scratch.plugin("link", src.toString(), "--yes").exit)

            val row = scratch.listJson().row()
            assertEquals("granted", row.text("grant"))
            assertEquals(JsonPrimitive(true), row["dev"])
            assertFalse(SystemFileSystem.exists(Path(scratch.home, "plugins", "demo", "versions")))
            assertTrue(", dev" in scratch.plugin("list").out.joinToString("\n"))

            scratch.write(Path(src, "plugin.wasm"), "rebuilt wasm bytes")
            assertEquals("granted", scratch.listJson().row().text("grant"), "a rebuild keeps the grant")

            scratch.write(Path(src, "plugin.toml"), manifest("demo") + "\n[capabilities]\nkv = true\n")
            val widened = scratch.listJson().row()
            assertEquals("needs_approval", widened.text("grant"))
            assertEquals<JsonElement>(JsonArray(listOf(JsonPrimitive("kv"))), widened.getValue("grant_added"))

            val update = scratch.plugin("update", "demo")
            assertEquals(EXIT_FAILURE, update.exit)
            assertEquals(listOf("plugin demo: linked plugin: rebuild in place"), update.out)
            assertEquals(listOf("Error: not every plugin was updated"), update.err)
        }

    @Test
    fun aUrlOrGitSourceIsRefusedBeforeAnythingIsFetched() =
        withHome { root ->
            val scratch = Scratch(root)
            for (source in listOf("https://example.invalid/p.tar.gz", "git+https://example.invalid/p")) {
                val ran = scratch.plugin("install", source, "--yes")
                assertEquals(EXIT_FAILURE, ran.exit)
                assertTrue(ran.err.single().startsWith("Error: cox plugin install takes a local package directory"))
            }
            assertFalse(SystemFileSystem.exists(Path(scratch.home, "plugins")))
        }

    @Test
    fun doctorRowsReportHealthyBrokenAndUngrantedPlugins() =
        withHome { root ->
            val scratch = Scratch(root)
            scratch.installed("healthy")
            SystemFileSystem.createDirectories(Path(scratch.home, "plugins", "broken"))
            val ungranted = scratch.source("src-ungranted")
            scratch.writePlugin(ungranted, "ungranted")
            scratch.plugin("install", ungranted.toString())

            val rows =
                Json
                    .parseToJsonElement(scratch.cox("doctor", "--json").out.joinToString("\n"))
                    .jsonArray
                    .map { it.jsonObject }
                    .filter { it.text("check").startsWith("plugin ") }

            assertEquals(listOf("plugin broken", "plugin healthy", "plugin ungranted"), rows.map { it.text("check") })
            assertEquals(listOf("warn", "ok", "warn"), rows.map { it.text("status") })
            assertTrue(rows[0].text("detail").startsWith("skipped: cannot read "), rows[0].text("detail"))
            assertEquals(listOf("loaded", "not granted"), rows.drop(1).map { it.text("detail") })
        }
}
