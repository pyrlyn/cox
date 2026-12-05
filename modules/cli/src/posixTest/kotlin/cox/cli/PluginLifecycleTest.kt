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

/** `cox plugin update` and `remove`, from the archive's `tests/it/plugin_cli.rs`. */
class PluginLifecycleTest {
    @Test
    fun updateChecksRegrantsAndRollsBackToTheOldDigest() =
        withHome { root ->
            val scratch = Scratch(root)
            val src = scratch.source("src")
            val old = scratch.installed(src = src)
            assertTrue("up to date" in scratch.plugin("update", "demo").out.joinToString())

            scratch.write(Path(src, "plugin.wasm"), "rebuilt wasm bytes")
            scratch.write(Path(src, "plugin.toml"), manifest("demo") + "\n[capabilities]\nkv = true\n")
            val check = scratch.plugin("update", "demo", "--check").out
            assertTrue(check.any { it.startsWith("plugin demo: $old -> ") }, check.toString())
            assertTrue("  + kv (new)" in check, check.toString())
            assertEquals(old, scratch.current(), "--check changes nothing")
            assertEquals(1, SystemFileSystem.list(Path(scratch.home, "plugins", "demo", "versions")).size)

            scratch.plugin("update", "demo")
            assertEquals(old, scratch.current(), "no re-grant, no switch")

            scratch.plugin("update", "demo", "--yes")
            val new = scratch.current()
            assertNotEquals(old, new)
            assertEquals(new, scratch.listJson().row().text("digest12"))
            assertEquals("granted", scratch.listJson().row().text("grant"))

            val back = scratch.plugin("update", "demo", "--rollback").out
            assertEquals(old, scratch.current(), back.toString())
            assertTrue(back.none { "waits for approval" in it }, back.toString())
            assertEquals("granted", scratch.listJson().row().text("grant"))
            assertTrue(SystemFileSystem.exists(Path(scratch.home, "plugins", "demo", "versions", new)))
        }

    @Test
    fun headlessNeverApprovesAnUpdateEvenWhenStdinSaysYes() =
        withHome { root ->
            val scratch = Scratch(root)
            val src = scratch.source("src")
            val old = scratch.installed(src = src)
            scratch.write(Path(src, "plugin.wasm"), "rebuilt wasm bytes")

            val out = scratch.cox(listOf("plugin", "update", "demo"), stdin = listOf("y")).out
            assertTrue(
                "warning: update for demo waits for approval: run `cox plugin update demo`" in out,
                out.toString(),
            )
            assertEquals(old, scratch.current())

            scratch.plugin("disable", "demo")
            scratch.plugin("update", "demo", "--yes")
            val new = scratch.current()
            assertNotEquals(old, new)
            val rollback = scratch.plugin("update", "demo", "--rollback").out
            assertTrue(rollback.any { "run `cox plugin update demo --rollback`" in it }, rollback.toString())
            assertEquals(new, scratch.current())
        }

    @Test
    fun removeDeletesFilesGrantsAndDataAndLeavesASiblingAlone() =
        withHome { root ->
            val scratch = Scratch(root)
            scratch.installed("demo")
            val digest = scratch.listJson().row().text("digest")
            scratch.installed("sibling")
            withStore(scratch.home) { store ->
                store.plugins().kvPut("demo", "k", "demo-value".encodeToByteArray())
                store.plugins().kvPut("sibling", "k", "sibling-value".encodeToByteArray())
            }

            assertTrue("plugin demo removed" in scratch.plugin("remove", "demo", "--yes").out)

            assertFalse(SystemFileSystem.exists(Path(scratch.home, "plugins", "demo")))
            val rows =
                scratch
                    .listJson()
                    .getValue("plugins")
                    .jsonArray
                    .map { it.jsonObject }
            assertEquals(listOf("sibling"), rows.map { it.text("id") })
            assertEquals("granted", rows.single().text("grant"))
            withStore(scratch.home) { store ->
                assertNull(store.plugins().kvGet("demo", "k"))
                assertContentEquals("sibling-value".encodeToByteArray(), store.plugins().kvGet("sibling", "k"))
                assertNull(store.plugins().grantGet("demo", GrantScope.User, digest))
            }
        }

    @Test
    fun removeAlsoDeletesThePluginsDataDirectoryUnlessItKeepsData() =
        withHome { root ->
            val scratch = Scratch(root)
            scratch.installed("demo")
            scratch.installed("kept")
            scratch.write(Path(scratch.home, "plugin-data", "demo", "cache", "x"), "x")
            scratch.write(Path(scratch.home, "plugin-data", "kept", "cache", "x"), "x")

            scratch.plugin("remove", "demo", "--yes")
            scratch.plugin("remove", "kept", "--keep-data", "--yes")

            assertFalse(SystemFileSystem.exists(Path(scratch.home, "plugin-data", "demo")))
            assertTrue(SystemFileSystem.exists(Path(scratch.home, "plugin-data", "kept", "cache", "x")))
        }

    @Test
    fun removeKeepDataKeepsTheStoredValues() =
        withHome { root ->
            val scratch = Scratch(root)
            scratch.installed("demo")
            withStore(scratch.home) { it.plugins().kvPut("demo", "k", "keep-me".encodeToByteArray()) }

            val out = scratch.plugin("remove", "demo", "--keep-data", "--yes").out

            assertTrue("plugin demo: kept its stored data (--keep-data)" in out, out.toString())
            assertFalse(SystemFileSystem.exists(Path(scratch.home, "plugins", "demo")))
            withStore(
                scratch.home,
            ) { assertContentEquals("keep-me".encodeToByteArray(), it.plugins().kvGet("demo", "k")) }
        }

    @Test
    fun removeWithoutYesOrOfAnUnknownIdDeletesNothing() =
        withHome { root ->
            val scratch = Scratch(root)
            scratch.installed("demo")

            assertEquals(listOf("plugin demo not removed"), scratch.plugin("remove", "demo").out)
            assertTrue(SystemFileSystem.exists(Path(scratch.home, "plugins", "demo")))
            assertEquals(listOf("plugin ghost not found"), scratch.plugin("remove", "ghost", "--yes").out)
        }

    @Test
    fun removeOfAProjectPluginKeepsItsFilesAndNotesWhatStillNamesIt() =
        withHome { root ->
            val scratch = Scratch(root)
            scratch.repository()
            val dir = Path(scratch.cwd, ".cox", "plugins", "proj")
            scratch.writePlugin(dir, "proj")
            scratch.plugin("enable", "proj", "--project", "--yes")
            withStore(scratch.home) { it.plugins().kvPut("proj", "k", "v".encodeToByteArray()) }
            scratch.write(Path(scratch.home, "keybindings.toml"), "[keys]\nplugin.proj.open = \"ctrl+p\"\n")

            val out = scratch.plugin("remove", "proj", "--yes").out

            assertTrue(out.any { "its files at" in it && "stay" in it }, out.toString())
            assertTrue(
                "note: keybindings.toml still references proj: plugin.proj.open = \"ctrl+p\"" in out,
                out.toString(),
            )
            assertTrue(SystemFileSystem.exists(Path(dir, "plugin.toml")))
            withStore(scratch.home) { assertNull(it.plugins().kvGet("proj", "k")) }
            assertEquals("needs_approval", scratch.listJson().row().text("grant"))
        }
}
