package cox.pluginapi

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * What an IDE host (Kerf) reads from the plugin contract: the `[capabilities.ide]` classes, the grant line each one
 * becomes and the two process tables. The archive's schema is the source of the class names and levels, so a class
 * added or renamed there fails here before a host's gate silently stops matching it.
 */
class IdeContractTest {
    private val defs: JsonObject =
        Json
            .parseToJsonElement(PluginSchemaData.files.getValue("plugin.schema.json"))
            .jsonObject
            .getValue("\$defs")
            .jsonObject

    private fun properties(def: String): JsonObject = member(def, "properties").jsonObject

    private fun member(
        def: String,
        key: String,
    ): JsonElement = defs.getValue(def).jsonObject.getValue(key)

    // A unit-only Rust enum is a `oneOf` of `const`s in this schema.
    private fun enumValues(def: String): List<String> =
        member(def, "oneOf").jsonArray.map { variant ->
            variant.jsonObject
                .getValue("const")
                .jsonPrimitive.content
        }

    // The grant line names the schema implies: `ide.<class>` for a flag, `ide.<class>.<level>` for a level.
    private fun linesFromSchema(): Set<String> =
        properties("IdeCaps")
            .flatMap { (name, node) ->
                val variants = node.jsonObject["anyOf"]?.jsonArray.orEmpty()
                val ref = variants.firstNotNullOfOrNull { it.jsonObject["\$ref"] }
                if (ref == null) {
                    listOf("ide.$name")
                } else {
                    enumValues(ref.jsonPrimitive.content.substringAfterLast('/')).map { "ide.$name.$it" }
                }
            }.toSet()

    @Test
    fun theSchemaNamesExactlyTheSixClassesAndTheirLevels() {
        assertEquals(setOf("buffer", "lsp", "dap", "index", "terminal", "git"), properties("IdeCaps").keys)
        assertEquals(listOf("read", "edit"), enumValues("BufferAccess"))
        assertEquals(listOf("read", "write"), enumValues("GitAccess"))
    }

    @Test
    fun everyGrantLineTheSchemaImpliesIsOneTheMaximalRequestEmitsAndNoOtherIs() {
        val everything =
            IdeCaps(
                buffer = BufferAccess.Edit,
                lsp = true,
                dap = true,
                index = true,
                terminal = true,
                git = GitAccess.Write,
            )
        assertEquals(linesFromSchema(), everything.grantLines().toSet())
        assertEquals(everything.grantLines().size, everything.grantLines().toSet().size)
    }

    @Test
    fun aHigherLevelListsItsLowerLinesSoWideningAddsExactlyOneLine() {
        for (levels in listOf(BufferAccess.Read to BufferAccess.Edit)) {
            val read = IdeCaps(buffer = levels.first).grantLines()
            val edit = IdeCaps(buffer = levels.second).grantLines()
            assertEquals(listOf("ide.buffer.edit"), edit - read.toSet())
            assertTrue(edit.containsAll(read))
        }
        val read = IdeCaps(git = GitAccess.Read).grantLines()
        val write = IdeCaps(git = GitAccess.Write).grantLines()
        assertEquals(listOf("ide.git.write"), write - read.toSet())
        assertTrue(write.containsAll(read))
    }

    @Test
    fun theIdeLinesNeverCollideWithTheTerminalKeysLine() {
        val caps = Capabilities(ide = IdeCaps(terminal = true), terminal = TerminalCaps(keys = true))
        assertTrue(caps.ide.grantLines().none { it.startsWith("terminal.") })
        assertEquals(listOf("ide.terminal"), caps.ide.grantLines())
    }

    @Test
    fun aPackageWithoutWasmMayNotRequestAnIdeClass() {
        val bare = PluginManifest(api = 1u, id = "ide-only", version = "0.1.0", name = "ide")
        assertEquals(
            ManifestError.MissingWasm,
            bare.copy(capabilities = Capabilities(ide = IdeCaps(lsp = true))).validate(),
        )
        assertEquals(
            ManifestError.MissingWasm,
            bare.copy(capabilities = Capabilities(ide = IdeCaps(git = GitAccess.Read))).validate(),
        )
    }

    @Test
    fun theProcessTablesRequireTheFieldsTheSchemaRequires() {
        for (def in listOf("LanguageServerDecl", "DebugAdapterDecl")) {
            val required = member(def, "required").jsonArray.map { it.jsonPrimitive.content }
            assertEquals(setOf("name", "command"), required.toSet(), def)
        }
        assertEquals(
            setOf("name", "languages", "globs", "command", "args", "env", "config"),
            properties("LanguageServerDecl").keys,
        )
        assertEquals(
            setOf("name", "languages", "command", "args", "env", "config"),
            properties("DebugAdapterDecl").keys,
        )
    }

    @Test
    fun aServerNameMustFitOnceJoinedToThePluginId() {
        val long = "x".repeat(MAX_JOINED_NAME)
        val m =
            PluginManifest(
                api = 1u,
                id = "ide-only",
                version = "0.1.0",
                name = "ide",
                languageServers = listOf(LanguageServerDecl(long, languages = listOf("rust"), command = "ls")),
            )
        assertNotNull(m.validate(), "a name that cannot be joined as <id>-<name> must be refused")
    }

    @Test
    fun theRoutingErrorsReadTheWayTheArchivesDid() {
        assertEquals(
            "[[language_servers]] \"ra\" needs languages or globs, or it never starts",
            ManifestError.LanguageServerUnrouted("ra").message,
        )
        assertEquals(
            "[[debug_adapters]] \"lldb\" needs languages, or it never starts",
            ManifestError.DebugAdapterUnrouted("lldb").message,
        )
        assertEquals(
            "[[language_servers]] name \"ra\" is declared twice",
            ManifestError.DuplicateLanguageServer("ra").message,
        )
    }

    private companion object {
        // Over any limit the id-joined name rule can set, which is 64 characters for the whole `<id>-<name>`.
        const val MAX_JOINED_NAME = 64
    }
}
