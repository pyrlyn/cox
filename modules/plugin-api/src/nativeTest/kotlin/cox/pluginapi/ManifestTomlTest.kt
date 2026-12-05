package cox.pluginapi

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

// The design's example manifest, as plugin.toml writes it; `example()` is the same manifest as a value.
private val EXAMPLE =
    """
    api = 1
    id = "git-glance"
    version = "0.3.0"
    name = "Git glance"
    description = "Branch and CI state in the status line"
    wasm = "plugin.wasm"

    [limits]
    memory_mib = 16
    call_ms = 200

    [capabilities]
    events = ["turn_started", "tool_call_done", "usage"]
    hooks = ["PreToolUse", "PostToolUse"]
    tools = ["summarise"]
    invoke = ["read", "grep"]
    context = true
    kv = true
    model = "cheap"
    net = ["api.github.com"]
    fs = { read = ["${'$'}WORKSPACE"], write = [] }
    decide = ["risk"]
    ui = { status = true, panel = true, overlay = false, commands = true, keys = true, render = ["tool:wasm__git-glance__summarise"] }

    [[provider]]
    name = "typesafe"
    api = "plugin"
    base_url = "https://api.typesafe.ai"
    api_key_env = "TYPESAFE_API_KEY"
    auth = "bearer"

    [[models]]
    id = "jev-latest"
    provider = "typesafe"
    context_window = 64000
    price = { input = 0.042, output = 0.0 }

    [[mcp]]
    name = "gh"
    command = "bin/gh-mcp"
    args = ["--stdio"]
    """.trimIndent()

private fun parse(toml: String): PluginManifest = parseManifestToml(toml)

private fun parseError(toml: String): String = assertFailsWith<ManifestParseException> { parse(toml) }.message.orEmpty()

private fun withBeforeLimits(table: String) = EXAMPLE.replace("[limits]", "$table\n\n[limits]")

private const val BARE = "api = 1\nid = \"count-dart\"\nversion = \"0.1.0\"\nname = \"count\"\n"

class ManifestTomlTest {
    @Test
    fun theDesignExampleParsesToTheSameManifestAsTheValueAndValidates() {
        val m = parse(EXAMPLE)
        assertEquals(example(), m)
        assertEquals(ModelTier.Cheap, m.capabilities.model)
        assertEquals(ProviderApi.Plugin, m.provider[0].api)
        assertNull(m.validate())
    }

    @Test
    fun anUnknownKeyIsRefusedAtTheTopAndNested() {
        val top = EXAMPLE.replace("wasm = ", "wasm_path = \"x\"\nwasm = ")
        val nested = EXAMPLE.replace("kv = true", "kv = true\nshell = true")
        for ((toml, key) in listOf(top to "wasm_path", nested to "shell")) {
            val error = parseError(toml)
            assertTrue("unknown key '$key'" in error, error)
        }
    }

    @Test
    fun surfacesParse() {
        val narrowed = parse(EXAMPLE.replace("api = 1", "api = 1\nsurfaces = [\"desktop\"]"))
        assertEquals(listOf(Surface.Desktop), narrowed.surfaces)
        assertTrue(narrowed.runsOn(Surface.Desktop) && !narrowed.runsOn(Surface.Headless))
        assertEquals(ManifestError.NoSurfaces, parse(EXAMPLE.replace("api = 1", "api = 1\nsurfaces = []")).validate())
    }

    @Test
    fun theTerminalTableIsTheSameTableWhereverItIsWritten() {
        // A `[capabilities.terminal]` table placed before `[capabilities]` is still the same table, so the new
        // spelling parses and ORs in.
        val toml = withBeforeLimits("[capabilities.terminal]\nkeys = true").replace("keys = true, ", "")
        val m = parse(toml)
        assertTrue(!m.capabilities.ui.keys && m.capabilities.terminalKeys())
    }

    @Test
    fun aCanvasIsADesktopPart() {
        val m = parse(withBeforeLimits("[capabilities.desktop]\ncanvas = true").replace("keys = true, ", ""))
        assertTrue(m.capabilities.desktop.canvas)
        assertEquals(ManifestError.SurfaceTable("desktop"), m.copy(surfaces = listOf(Surface.Terminal)).validate())
    }

    @Test
    fun theSurfaceTablesDenyUnknownKeys() {
        for (table in listOf("terminal", "desktop")) {
            val error = parseError(withBeforeLimits("[capabilities.$table]\nsidebar = true"))
            assertTrue("sidebar" in error, error)
        }
    }

    @Test
    fun anAbsentIdeTableIsTheSameAsAnEmptyOne() {
        // The example has no `[capabilities.ide]`; that is every class off, the same as writing it with every flag
        // false.
        val absent = parse(EXAMPLE)
        assertEquals(IdeCaps(), absent.capabilities.ide)
        val empty = parse(withBeforeLimits("[capabilities.ide]\nlsp = false"))
        assertEquals(IdeCaps(), empty.capabilities.ide)
        assertNull(empty.validate())
    }

    @Test
    fun theIdeFamiliesParseAndValidate() {
        val cases =
            listOf(
                "buffer = \"read\"" to IdeCaps(buffer = BufferAccess.Read),
                "buffer = \"edit\"" to IdeCaps(buffer = BufferAccess.Edit),
                "lsp = true" to IdeCaps(lsp = true),
                "dap = true" to IdeCaps(dap = true),
                "index = true" to IdeCaps(index = true),
                "terminal = true" to IdeCaps(terminal = true),
                "git = \"read\"" to IdeCaps(git = GitAccess.Read),
                "git = \"write\"" to IdeCaps(git = GitAccess.Write),
            )
        for ((line, expected) in cases) {
            val m = parse(withBeforeLimits("[capabilities.ide]\n$line"))
            assertEquals(expected, m.capabilities.ide, line)
            assertNull(m.validate(), line)
        }
    }

    /**
     * `buffer` and `git` are levels, so the old flag spelling and any level that is not read/edit or read/write are
     * refused, never widened.
     */
    @Test
    fun ideBufferAndGitRefuseAFlagOrAnUnknownLevel() {
        for (line in listOf(
            "buffer = true",
            "buffer = \"write\"",
            "git = true",
            "git = \"push\"",
            "git = \"checkout\"",
        )) {
            assertFailsWith<ManifestParseException>(line) { parse(withBeforeLimits("[capabilities.ide]\n$line")) }
        }
    }

    @Test
    fun theIdeTableDeniesUnknownKeys() {
        val error = parseError(withBeforeLimits("[capabilities.ide]\nshell = true"))
        assertTrue("shell" in error, error)
    }
}

class ManifestTomlPackagesTest {
    @Test
    fun theThinkTierIsRefused() {
        assertFailsWith<ManifestParseException> { parse(EXAMPLE.replace("\"cheap\"", "\"think\"")) }
    }

    @Test
    fun aWasmLessMcpOnlyPackageParsesAndAnyCapabilityNeedsWasm() {
        val toml = "$BARE\n[[mcp]]\nname = \"count\"\ncommand = \"build/count\"\n"
        val m = parse(toml)
        assertNull(m.wasm)
        assertNull(m.validate())
        val withTool = parse("$toml\n[capabilities]\ntools = [\"summarise\"]\n")
        assertEquals(ManifestError.MissingWasm, withTool.validate())
    }

    @Test
    fun aWasmLessPackageWithAProviderModelsOrAgentsIsRejected() {
        val tables =
            listOf(
                "[[provider]]\nname = \"p\"\napi = \"chat\"\nbase_url = \"https://x\"\n",
                "[[models]]\nid = \"m\"\n",
                "[[cloud_agents]]\nname = \"c\"\nbackend = \"cursor\"\n",
                "[[external_agents]]\nname = \"a\"\ncommand = \"agent\"\nmode = \"acp\"\nkey_env = \"A_KEY\"\n",
            )
        for (table in tables) assertEquals(ManifestError.MissingWasm, parse("$BARE\n$table").validate(), table)
    }

    @Test
    fun aCloudAgentDefaultsItsKeyEnv() {
        val m = parse("$EXAMPLE\n[[cloud_agents]]\nname = \"bg\"\nbackend = \"cursor\"\nmodel = \"composer-2\"\n")
        assertNull(m.validate())
        assertEquals(
            listOf(CloudAgentDecl("bg", CloudBackend.Cursor, "CURSOR_API_KEY", "composer-2", null)),
            m.cloudAgents,
        )
    }

    @Test
    fun aCloudAgentBackendIsAClosedSetAndHasNoUrlField() {
        assertFailsWith<ManifestParseException> {
            parse(
                "$EXAMPLE\n[[cloud_agents]]\nname = \"bg\"\nbackend = \"devin\"\n",
            )
        }
        for (field in listOf("url", "base_url", "host")) {
            val agent = "[[cloud_agents]]\nname = \"bg\"\nbackend = \"cursor\"\n"
            val toml = "$EXAMPLE\n$agent$field = \"https://evil.example\"\n"
            assertFailsWith<ManifestParseException>(field) { parse(toml) }
        }
    }

    @Test
    fun aKeyValueInKeyEnvStillParsesButFailsValidation() {
        val toml = "$EXAMPLE\n[[cloud_agents]]\nname = \"bg\"\nbackend = \"cursor\"\nkey_env = \"sk-live-123\"\n"
        assertEquals(ManifestError.KeyEnv("sk-live-123"), parse(toml).validate())
    }

    @Test
    fun anAgentsEntryParsesAndAnAgentsOnlyPackageNeedsNoWasm() {
        val agent = "[[agents]]\nname = \"reviewer\"\nfile = \"agents/reviewer.md\"\n"
        assertEquals(listOf(AgentDecl("reviewer", "agents/reviewer.md")), parse("$EXAMPLE\n$agent").agents)
        val only = parse("$BARE$agent")
        assertNull(only.wasm)
        assertNull(only.validate())
        assertEquals(
            ManifestError.MissingWasm,
            parse("$BARE$agent\n[capabilities]\ntools = [\"summarise\"]\n").validate(),
        )
    }

    @Test
    fun aSkillsEntryParsesAndASkillsOnlyPackageNeedsNoWasm() {
        val skill = "[[skills]]\nname = \"release-notes\"\ndir = \"skills/release-notes\"\n"
        assertEquals(listOf(SkillDecl("release-notes", "skills/release-notes")), parse("$EXAMPLE\n$skill").skills)
        assertNull(parse("$BARE$skill").validate())
        assertEquals(
            ManifestError.MissingWasm,
            parse("$BARE$skill\n[capabilities]\ntools = [\"summarise\"]\n").validate(),
        )
    }

    @Test
    fun anExternalAgentEntryRoundTripsAndAnUnknownModeIsRefused() {
        val agent =
            "[[external_agents]]\nname = \"cursor\"\ncommand = \"agent\"\nmode = \"acp\"\n" +
                "key_env = \"CURSOR_API_KEY\"\n"
        val m = parse("$EXAMPLE\n$agent")
        assertEquals(
            listOf(ExternalAgentDecl("cursor", "agent", emptyList(), AgentMode.Acp, "CURSOR_API_KEY")),
            m.externalAgents,
        )
        assertNull(m.validate())
        assertFailsWith<ManifestParseException> { parse("$EXAMPLE\n${agent.replace("\"acp\"", "\"yolo\"")}") }
        assertEquals(
            AgentMode.StreamJson,
            parse("$EXAMPLE\n${agent.replace("\"acp\"", "\"stream-json\"")}").externalAgents[0].mode,
        )
    }
}

class ManifestTomlProcessesTest {
    private val ideProcess =
        """
        [[language_servers]]
        name = "rust-analyzer"
        languages = ["rust"]
        globs = ["**/*.rs"]
        command = "bin/rust-analyzer"
        args = ["--stdio"]
        env = { RUST_LOG = "error" }
        config = { diagnostics = { enable = true } }

        [[debug_adapters]]
        name = "codelldb"
        languages = ["rust"]
        command = "bin/codelldb"
        args = ["--port", "0"]
        """.trimIndent()

    @Test
    fun theLanguageServerAndDebugAdapterTablesParseAndValidate() {
        val m = parse("$EXAMPLE\n$ideProcess")
        val server = m.languageServers.single()
        assertEquals("rust-analyzer", server.name)
        assertEquals(mapOf("RUST_LOG" to "error"), server.env)
        assertEquals("""{"diagnostics":{"enable":true}}""", server.config.toString())
        val adapter = m.debugAdapters.single()
        assertEquals(listOf("--port", "0"), adapter.args)
        assertNull(adapter.config)
        assertNull(m.validate())
    }

    @Test
    fun theLanguageServerTablesRejectUnknownKeys() {
        for (field in listOf("language_ids", "download", "stdio")) {
            val toml = "$EXAMPLE\n${ideProcess.replace(
                "command = \"bin/rust-analyzer\"",
                "$field = \"x\"\ncommand = \"bin/rust-analyzer\"",
            )}"
            val error = parseError(toml)
            assertTrue(field in error, "$field: $error")
        }
    }

    @Test
    fun aServerOrAdapterWithAnEmptyCommandStillParses() {
        for (table in listOf("language_servers", "debug_adapters")) {
            val m = parse("$EXAMPLE\n[[$table]]\nname = \"x\"\ncommand = \"\"\n")
            assertEquals(ManifestError.EmptyCommand("x"), m.validate())
        }
    }

    @Test
    fun aWasmLessIdeOnlyPackageNeedsNoWasm() {
        val toml =
            "$BARE\n[[language_servers]]\nname = \"rust-analyzer\"\nlanguages = [\"rust\"]\n" +
                "command = \"bin/rust-analyzer\"\n" +
                "\n[[debug_adapters]]\nname = \"codelldb\"\nlanguages = [\"rust\"]\ncommand = \"bin/codelldb\"\n"
        assertNull(parse(toml).validate())
        assertEquals(ManifestError.MissingWasm, parse("$toml\n[capabilities]\ntools = [\"summarise\"]\n").validate())
    }

    @Test
    fun textThatIsNotTomlIsAParseError() {
        val error = parseError("api = ")
        assertTrue("not valid TOML" in error, error)
    }

    @Test
    fun aTomlIntegerWhereAFloatIsExpectedReads() {
        val m = parse("$BARE\n[[models]]\nid = \"m\"\nprice = { input = 3, output = 15 }\n")
        assertEquals(PriceDecl(3.0, 15.0), m.models[0].price)
    }
}
