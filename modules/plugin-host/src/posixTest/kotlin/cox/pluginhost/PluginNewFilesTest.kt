package cox.pluginhost

import cox.pluginapi.parseManifestToml
import cox.pluginapi.validate
import fs.createDirAll
import fs.isDir
import fs.readText
import kotlinx.io.files.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Ported from the archive's `plugin_new.rs` tests that touch disk; each manifest goes through the host's own parser
// and validator, so the scaffold and the loader agree.
class PluginNewFilesTest {
    private fun written(
        root: String,
        id: String,
        lang: PluginLang,
        with: List<NewCapability>,
    ): String {
        val dir = "$root/$id"
        writeScaffold(dir, scaffold(id, lang, with))
        return dir
    }

    @Test
    fun everyFileIsWrittenUnderTheFolder() =
        scratch { root ->
            val files = scaffold("demo", PluginLang.RUST, listOf(NewCapability.STATUS))
            writeScaffold("$root/demo", files)
            for (file in files) assertEquals(file.content, readText(Path("$root/demo/${file.path}")), file.path)
        }

    @Test
    fun anExistingFolderIsNeverOverwritten() =
        scratch { root ->
            createDirAll(Path("$root/demo"))
            val error = assertFailsWith<PluginNewException> { writeScaffold("$root/demo", emptyList()) }
            assertEquals("$root/demo already exists; a new plugin never overwrites", error.message)
            assertTrue(isDir(Path("$root/demo")))
        }

    @Test
    fun goAndKotlinManifestsValidateAsWasiGuests() =
        scratch { root ->
            val with = listOf(NewCapability.STATUS, NewCapability.HOOK, NewCapability.COMMAND)
            for ((id, lang) in listOf("demo-go" to PluginLang.GO, "demo-kt" to PluginLang.KOTLIN)) {
                val manifest = parseManifestToml(readText(Path("${written(root, id, lang, with)}/$MANIFEST_FILE")))
                assertNull(manifest.validate(), id)
                assertTrue(manifest.wasi, "$id runs under WASI")
                assertEquals("${id.replace('-', '_')}.wasm", manifest.wasm)
            }
        }

    @Test
    fun aDartManifestValidatesWithNoWasm() =
        scratch { root ->
            val dir = written(root, "demo", PluginLang.DART, listOf(NewCapability.MCP))
            val manifest = parseManifestToml(readText(Path("$dir/$MANIFEST_FILE")))
            assertNull(manifest.validate())
            assertNull(manifest.wasm)
        }
}
