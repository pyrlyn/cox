package cox.pluginhost

import cox.pluginhost.NewCapability.COMMAND
import cox.pluginhost.NewCapability.HOOK
import cox.pluginhost.NewCapability.MCP
import cox.pluginhost.NewCapability.PANEL
import cox.pluginhost.NewCapability.STATUS
import cox.pluginhost.NewCapability.TOOL
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Ported from the archive's `plugin_new.rs` tests.
class PluginNewTest {
    private fun file(
        files: List<ScaffoldFile>,
        path: String,
    ): String = files.single { it.path == path }.content

    // The one check a per-capability `contains` cannot make: a stripped block leaving a fragment of a sibling behind.
    private fun assertBalanced(source: String) {
        assertEquals(source.count { it == '{' }, source.count { it == '}' }, "unbalanced braces:\n$source")
    }

    @Test
    fun aNameThatBreaksThePluginIdRuleIsRefused() {
        for (bad in listOf("Demo", "1demo", "d", "de_mo", "")) {
            val error = assertFailsWith<PluginNewException>(bad) { scaffold(bad, PluginLang.RUST, emptyList()) }
            assertTrue("must match" in error.message.orEmpty(), error.message)
        }
        assertTrue(scaffold("demo", PluginLang.RUST, emptyList()).isNotEmpty())
    }

    @Test
    fun anUnknownLanguageOrCapabilityWordIsRefusedWithItsWords() {
        val lang = assertFailsWith<PluginNewException> { scaffold("demo", "cobol", emptyList()) }
        assertEquals("unknown plugin language \"cobol\"", lang.message)
        val with = assertFailsWith<PluginNewException> { scaffold("demo", "rust", listOf("status", "wings")) }
        assertEquals("unknown capability in --with: [\"status\", \"wings\"]", with.message)
        assertEquals(scaffold("demo", PluginLang.GO, listOf(STATUS)), scaffold("demo", "Go", listOf("STATUS")))
    }

    @Test
    fun dartTakesOnlyToolAndMcp() {
        val error = assertFailsWith<PluginNewException> { scaffold("demo", PluginLang.DART, listOf(STATUS)) }
        assertTrue("wasm" in error.message.orEmpty() && "tool,mcp" in error.message.orEmpty(), error.message)
        for (with in listOf(listOf(TOOL), listOf(MCP), emptyList())) scaffold("demo", PluginLang.DART, with)
        for (bad in NewCapability.entries - setOf(TOOL, MCP)) {
            assertFailsWith<PluginNewException>("$bad") { scaffold("demo", PluginLang.DART, listOf(bad)) }
        }
    }

    @Test
    fun dartWritesAnMcpOnlyManifestAndAPascalCaseClass() {
        val files = scaffold("demo", PluginLang.DART, listOf(MCP))
        val manifest = file(files, "plugin.toml")
        assertTrue("[[mcp]]" in manifest, manifest)
        assertFalse("[capabilities]" in manifest || "wasm =" in manifest || "cox:with" in manifest, manifest)
        val server = file(files, "bin/server.dart")
        assertTrue("class Demo" in server && "{{" !in server, server)
    }

    @Test
    fun theManifestDeclaresExactlyWhatWasChosen() {
        val manifest = file(scaffold("demo", PluginLang.RUST, listOf(STATUS, HOOK)), "plugin.toml")
        assertTrue("status = true" in manifest && "hooks = [\"PostToolUse\"]" in manifest, manifest)
        for (absent in listOf("panel = true", "commands = true", "[[provider]]", "[[mcp]]", "[[models]]")) {
            assertFalse(absent in manifest, "$absent in\n$manifest")
        }
    }

    @Test
    fun aBareScaffoldDeclaresNothingAndLeavesNoFragment() {
        val files = scaffold("demo", PluginLang.RUST, emptyList())
        val manifest = file(files, "plugin.toml")
        assertFalse("cox:with" in manifest || "= true" in manifest, manifest)
        val lib = file(files, "src/lib.rs")
        assertTrue("fn init" in lib, lib)
        assertFalse("fn hook" in lib || "fn render(" in lib || "Widget::Text" in lib || "cox:with" in lib, lib)
        assertBalanced(lib)
    }

    @Test
    fun libKeepsOnlyTheChosenStubs() {
        val lib = file(scaffold("demo", PluginLang.RUST, listOf(TOOL)), "src/lib.rs")
        assertTrue("fn tool_call" in lib && "tool_call => tool_call" in lib, lib)
        assertFalse("fn hook" in lib || "fn render(" in lib, lib)
        assertBalanced(lib)
    }

    @Test
    fun renderKeepsOnlyItsChosenNestedArm() {
        val status = file(scaffold("demo", PluginLang.RUST, listOf(STATUS)), "src/lib.rs")
        assertTrue("fn render(" in status && "StatusLeft | Slot::StatusRight" in status, status)
        assertFalse("Slot::Panel" in status, status)
        assertBalanced(status)
        val panel = file(scaffold("demo", PluginLang.RUST, listOf(PANEL)), "src/lib.rs")
        assertTrue("fn render(" in panel && "Slot::Panel" in panel, panel)
        assertFalse("StatusLeft" in panel, panel)
        assertBalanced(panel)
        val both = file(scaffold("demo", PluginLang.RUST, listOf(STATUS, PANEL)), "src/lib.rs")
        assertTrue("StatusLeft" in both && "Slot::Panel" in both, both)
        assertBalanced(both)
    }

    @Test
    fun goKeepsOnlyTheChosenExports() {
        val bare = file(scaffold("demo", PluginLang.GO, emptyList()), "main.go")
        assertTrue("//go:wasmexport cox_init" in bare, bare)
        // Directive lines only: the header comment names the directive too.
        assertEquals(1, Regex("\n//go:wasmexport ").findAll(bare).count(), bare)
        // An unused import does not compile in Go.
        assertFalse("encoding/json" in bare, bare)
        assertBalanced(bare)
        val tool = file(scaffold("demo", PluginLang.GO, listOf(TOOL)), "main.go")
        assertTrue("//go:wasmexport cox_tool_call" in tool && "\"encoding/json\"" in tool, tool)
        assertFalse("cox_hook" in tool || "cox_render" in tool, tool)
        assertBalanced(tool)
        val panel = file(scaffold("demo", PluginLang.GO, listOf(PANEL)), "main.go")
        assertTrue("cox.Panel" in panel && "StatusLeft" !in panel, panel)
        assertBalanced(panel)
    }

    @Test
    fun goAndKotlinFillEveryPlaceholder() {
        val go = scaffold("demo-go", PluginLang.GO, listOf(STATUS, HOOK, COMMAND))
        val kotlin = scaffold("demo-kt", PluginLang.KOTLIN, listOf(STATUS, HOOK, COMMAND))
        // Go source has `{{` of its own (a slice of struct literals), so only its placeholders are looked for there.
        for (f in go) assertFalse("cox:with" in f.content || "{{id}}" in f.content, "${f.path}:\n${f.content}")
        for (f in kotlin) assertFalse("cox:with" in f.content || "{{" in f.content, "${f.path}:\n${f.content}")
        assertTrue("-o demo_go.wasm -target wasip1" in file(go, "justfile"))
        assertTrue("rename { \"demo_kt.wasm\" }" in file(kotlin, "build.gradle.kts"))
        assertTrue("rootProject.name = \"demo-kt\"" in file(kotlin, "settings.gradle.kts"))
        assertEquals(".gitignore", go.last().path)
    }

    @Test
    fun kotlinKeepsOnlyTheChosenExports() {
        val main = "src/wasmWasiMain/kotlin/Main.kt"
        val bare = file(scaffold("demo", PluginLang.KOTLIN, emptyList()), main)
        assertEquals(1, Regex("@WasmExport").findAll(bare).count(), bare)
        assertTrue("fun cox_init()" in bare, bare)
        assertBalanced(bare)
        val tool = file(scaffold("demo", PluginLang.KOTLIN, listOf(TOOL)), main)
        assertTrue("fun cox_tool_call()" in tool && "putJsonArray(\"tools\")" in tool, tool)
        assertFalse("cox_hook" in tool || "cox_render" in tool, tool)
        assertBalanced(tool)
        val panel = file(scaffold("demo", PluginLang.KOTLIN, listOf(PANEL)), main)
        assertTrue("fun cox_render()" in panel && "slot == \"panel\"" in panel, panel)
        assertFalse("status.left" in panel, panel)
        assertBalanced(panel)
    }
}
