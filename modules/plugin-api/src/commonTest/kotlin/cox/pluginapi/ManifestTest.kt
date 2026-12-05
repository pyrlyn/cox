package cox.pluginapi

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The manifest checks on every target, over trees and typed values; the TOML text is read in `ManifestTomlTest`. */
class ManifestTest {
    @Test
    fun theDesignExampleRoundTripsThroughATreeAndValidates() {
        val m = parseManifest(example().toTree())
        assertEquals(example(), m)
        assertEquals(ModelTier.Cheap, m.capabilities.model)
        assertEquals(ProviderApi.Plugin, m.provider[0].api)
        assertNull(m.validate())
    }

    @Test
    fun anUnknownKeyIsRefusedAtEveryLevel() {
        val full =
            example().copy(
                languageServers = listOf(LanguageServerDecl("ls", languages = listOf("x"), command = "c")),
            )
        val paths =
            listOf(
                emptyList(),
                listOf("limits"),
                listOf("capabilities"),
                listOf("capabilities", "fs"),
                listOf("capabilities", "ui"),
                listOf("capabilities", "terminal"),
                listOf("capabilities", "desktop"),
                listOf("capabilities", "ide"),
                listOf("provider"),
                listOf("models"),
                listOf("models", "price"),
                listOf("mcp"),
                listOf("language_servers"),
            )
        for (path in paths) {
            val withModelPrice = full.toTree()
            val error =
                assertFailsWith<ManifestParseException>(path.toString()) {
                    parseManifest(withModelPrice.plant(path, "shell"))
                }
            assertTrue("shell" in error.message.orEmpty(), "$path: ${error.message}")
        }
    }

    @Test
    fun aMissingRequiredKeyOrAWrongTypeIsAParseError() {
        val tree = example().toTree()
        assertFailsWith<ManifestParseException> { parseManifest(kotlinx.serialization.json.JsonObject(tree - "id")) }
        assertFailsWith<ManifestParseException> {
            parseManifest(
                kotlinx.serialization.json.JsonObject(tree + ("api" to kotlinx.serialization.json.JsonPrimitive(-1))),
            )
        }
        assertFailsWith<ManifestParseException> { parseManifest(kotlinx.serialization.json.JsonPrimitive("api = 1")) }
    }

    @Test
    fun surfacesDefaultToEverySurface() {
        val m = example()
        assertNull(m.surfaces)
        for (surface in Surface.entries) assertTrue(m.runsOn(surface), surface.name)
        val narrowed = m.copy(surfaces = listOf(Surface.Desktop))
        assertTrue(narrowed.runsOn(Surface.Desktop) && !narrowed.runsOn(Surface.Headless))
    }

    @Test
    fun anEmptySurfacesListIsRejected() {
        assertEquals(ManifestError.NoSurfaces, example().copy(surfaces = emptyList()).validate())
    }

    @Test
    fun aSurfaceTableOutsideItsSurfacesIsRejected() {
        var m = example().copy(surfaces = listOf(Surface.Headless))
        // The example's `ui.keys` is a terminal part too.
        assertEquals(ManifestError.SurfaceTable("terminal"), m.validate())
        m = m.copy(capabilities = m.capabilities.copy(ui = m.capabilities.ui.copy(keys = false)))
        assertNull(m.validate())
        m = m.copy(capabilities = m.capabilities.copy(desktop = DesktopCaps(notify = true)))
        assertEquals(ManifestError.SurfaceTable("desktop"), m.validate())
        assertNull(m.copy(surfaces = listOf(Surface.Desktop, Surface.Headless)).validate())
    }

    @Test
    fun aCanvasIsADesktopPart() {
        val m = example().copy(capabilities = example().capabilities.copy(desktop = DesktopCaps(canvas = true)))
        assertNull(m.validate())
        assertEquals(ManifestError.SurfaceTable("desktop"), m.copy(surfaces = listOf(Surface.Terminal)).validate())
    }

    @Test
    fun uiKeysIsAnAliasOfTerminalKeys() {
        val old = example().capabilities
        assertTrue(old.ui.keys && !old.terminal.keys)
        assertTrue(old.terminalKeys())
        val new = old.copy(ui = old.ui.copy(keys = false), terminal = TerminalCaps(keys = true))
        assertTrue(!new.ui.keys && new.terminalKeys())
        assertFalse(Capabilities().terminalKeys())
    }

    @Test
    fun grantLinesNameEachClassAndAWriteLevelAlsoListsItsRead() {
        val cases =
            listOf(
                IdeCaps(buffer = BufferAccess.Read) to listOf("ide.buffer.read"),
                IdeCaps(buffer = BufferAccess.Edit) to listOf("ide.buffer.read", "ide.buffer.edit"),
                IdeCaps(lsp = true) to listOf("ide.lsp"),
                IdeCaps(dap = true) to listOf("ide.dap"),
                IdeCaps(index = true) to listOf("ide.index"),
                IdeCaps(terminal = true) to listOf("ide.terminal"),
                IdeCaps(git = GitAccess.Read) to listOf("ide.git.read"),
                IdeCaps(git = GitAccess.Write) to listOf("ide.git.read", "ide.git.write"),
            )
        for ((ide, lines) in cases) {
            val m = example().copy(capabilities = example().capabilities.copy(ide = ide))
            assertNull(m.validate(), lines.toString())
            assertEquals(lines, ide.grantLines())
        }
        assertEquals(emptyList(), IdeCaps().grantLines())
        // `ide.terminal` is the terminal-panel class and must not be read as `terminal.keys`.
        val caps = Capabilities(ide = IdeCaps(terminal = true), terminal = TerminalCaps(keys = true))
        assertEquals(listOf("ide.terminal"), caps.ide.grantLines())
        assertTrue(caps.terminalKeys())
    }

    @Test
    fun aNetEntryThatIsAUrlIsRejected() {
        for (entry in listOf(
            "https://api.github.com",
            "api.github.com/repos",
            "api.github.com:443",
            "user@api.github.com",
            "",
        )) {
            assertEquals(ManifestError.NetHost(entry), withNet(entry).validate(), entry)
        }
        assertNull(withNet("*.githubusercontent.com").validate())
    }

    private fun withNet(vararg hosts: String) =
        example().copy(capabilities = example().capabilities.copy(net = hosts.toList()))

    @Test
    fun netAllowsExactHostsAndStrictSubdomainsOfAWildcard() {
        val caps = withNet("api.github.com", "*.example.com").capabilities
        assertTrue(caps.netAllows("API.github.com"))
        assertTrue(caps.netAllows("a.b.example.com"))
        assertFalse(caps.netAllows("example.com"))
        assertFalse(caps.netAllows("evilexample.com"))
        assertFalse(caps.netAllows("github.com"))
    }

    @Test
    fun anIdOutsideTheRuleIsRejected() {
        for (id in listOf("git__glance", "Git-glance", "g", "1git", "a-very-long-plugin-id-xyz")) {
            assertEquals(ManifestError.Id(id), example().copy(id = id).validate(), id)
        }
        assertTrue(isPluginId("ab") && isPluginId("a".repeat(24)))
    }

    @Test
    fun aToolNameTooLongOncePrefixedIsRejected() {
        // 64 on its own, but not after `wasm__git-glance__`.
        val tool = "t".repeat(64)
        val m = example().copy(capabilities = example().capabilities.copy(tools = listOf(tool)))
        assertEquals(ManifestError.ToolName(tool), m.validate())
    }

    @Test
    fun anFsRootOutsideWorkspaceOrDataIsRejected() {
        for (root in listOf(
            "/etc",
            "\$HOME",
            "\$WORKSPACE/../x",
            "\$WORKSPACEX",
            "\$PLUGIN_DATA/",
            "\$WORKSPACE/./x",
        )) {
            val m = example().copy(capabilities = example().capabilities.copy(fs = FsCaps(read = listOf(root))))
            assertEquals(ManifestError.FsRoot(root), m.validate(), root)
        }
        val ok =
            example().copy(
                capabilities = example().capabilities.copy(fs = FsCaps(write = listOf("\$PLUGIN_DATA/cache"))),
            )
        assertNull(ok.validate())
    }

    @Test
    fun aBareRenderTargetIsRejected() {
        val m = example().copy(capabilities = example().capabilities.copy(ui = UiCaps(render = listOf("read"))))
        assertEquals(ManifestError.RenderTarget("read"), m.validate())
        val ok =
            example().copy(
                capabilities = example().capabilities.copy(ui = UiCaps(render = listOf("item:assistant_message"))),
            )
        assertNull(ok.validate())
    }

    @Test
    fun anMcpEntryWithBothCommandAndUrlIsRejected() {
        val m = example().copy(mcp = listOf(McpDecl("gh", command = "bin/gh-mcp", url = "https://example.com/mcp")))
        assertEquals(ManifestError.McpTransport("gh"), m.validate())
        assertEquals(ManifestError.McpTransport("gh"), example().copy(mcp = listOf(McpDecl("gh"))).validate())
    }

    @Test
    fun anotherApiMajorIsRejected() {
        assertEquals(ManifestError.ApiMajor(2u), example().copy(api = 2u).validate())
    }

    private fun bare(vararg parts: (PluginManifest) -> PluginManifest): PluginManifest =
        parts.fold(
            PluginManifest(api = 1u, id = "count-dart", version = "0.1.0", name = "count"),
        ) { m, part -> part(m) }

    @Test
    fun aWasmLessPackageOfOnlyDataTablesIsSound() {
        val packages =
            listOf(
                bare({ it.copy(mcp = listOf(McpDecl("count", command = "build/count"))) }),
                bare({ it.copy(agents = listOf(AgentDecl("reviewer", "agents/reviewer.md"))) }),
                bare({ it.copy(skills = listOf(SkillDecl("release-notes", "skills/release-notes"))) }),
                bare({
                    it.copy(
                        languageServers =
                            listOf(
                                LanguageServerDecl("ra", languages = listOf("rust"), command = "bin/ra"),
                            ),
                        debugAdapters =
                            listOf(
                                DebugAdapterDecl(
                                    name = "lldb",
                                    languages = listOf("rust"),
                                    command = "bin/lldb",
                                ),
                            ),
                    )
                }),
            )
        for (m in packages) {
            assertNull(m.wasm)
            assertNull(m.validate())
            // Every other capability class needs a wasm export to back it.
            val withTool = m.copy(capabilities = Capabilities(tools = listOf("summarise")))
            assertEquals(ManifestError.MissingWasm, withTool.validate())
        }
    }

    @Test
    fun aWasmLessPackageWithAProviderModelsOrAgentsIsRejected() {
        val variants =
            listOf(
                bare({ it.copy(provider = listOf(ProviderDecl("p", ProviderApi.Chat, "https://x"))) }),
                bare({ it.copy(models = listOf(ModelDecl("m"))) }),
                bare({ it.copy(cloudAgents = listOf(CloudAgentDecl("c", CloudBackend.Cursor))) }),
                bare(
                    {
                        it.copy(
                            externalAgents =
                                listOf(
                                    ExternalAgentDecl("a", "agent", mode = AgentMode.Acp, keyEnv = "A_KEY"),
                                ),
                        )
                    },
                ),
            )
        for (m in variants) assertEquals(ManifestError.MissingWasm, m.validate())
    }

    @Test
    fun aCloudAgentDefaultsItsKeyEnvAndNamesAFixedHost() {
        val agent = CloudAgentDecl("bg", CloudBackend.Cursor, model = "composer-2")
        assertEquals("CURSOR_API_KEY", agent.keyEnv)
        assertNull(example().copy(cloudAgents = listOf(agent)).validate())
        assertEquals("api.cursor.com", CloudBackend.Cursor.host)
        assertEquals("cursor", CloudBackend.Cursor.wireName)
        val bad = agent.copy(keyEnv = "sk-live-123")
        assertEquals(ManifestError.KeyEnv("sk-live-123"), example().copy(cloudAgents = listOf(bad)).validate())
    }

    @Test
    fun anAgentFileMustStayInsideThePackageAndBeMarkdown() {
        val agent = AgentDecl("reviewer", "agents/reviewer.md")
        val m = example().copy(agents = listOf(agent))
        assertNull(m.validate())
        for (bad in listOf(
            "../reviewer.md",
            "agents/../../x.md",
            "/etc/agent.md",
            "agents\\..\\x.md",
            "C:/x.md",
            "agents//x.md",
            "agents/reviewer.txt",
        )) {
            assertEquals(ManifestError.AgentFile(bad), m.copy(agents = listOf(agent.copy(file = bad))).validate(), bad)
        }
        assertEquals(ManifestError.DuplicateAgent("reviewer"), m.copy(agents = listOf(agent, agent)).validate())
        val long = "r".repeat(64)
        assertEquals(ManifestError.ToolName(long), m.copy(agents = listOf(agent.copy(name = long))).validate())
    }

    @Test
    fun aSkillDirMustStayInsideThePackageAndBeNamedForTheSkill() {
        val skill = SkillDecl("release-notes", "skills/release-notes")
        val m = example().copy(skills = listOf(skill))
        assertNull(m.validate())
        assertNull(m.copy(skills = listOf(skill.copy(dir = "release-notes"))).validate())
        val dirs =
            listOf(
                "../release-notes",
                "skills/../../release-notes",
                "/skills/release-notes",
                "skills\\release-notes",
                "C:/release-notes",
                "skills//release-notes",
                "skills/notes",
                "skills/release-notes/",
                "",
            )
        for (bad in dirs) {
            assertEquals(ManifestError.SkillDir(bad), m.copy(skills = listOf(skill.copy(dir = bad))).validate(), bad)
        }
        for (bad in listOf("Release", "release_notes", "", "r".repeat(65))) {
            assertEquals(ManifestError.SkillName(bad), m.copy(skills = listOf(skill.copy(name = bad))).validate())
        }
        assertEquals(ManifestError.DuplicateSkill("release-notes"), m.copy(skills = listOf(skill, skill)).validate())
    }

    @Test
    fun anExternalAgentKeyEnvMustBeAVariableNameAndItsNameMustFitOncePrefixed() {
        val agent = ExternalAgentDecl("cursor", "agent", mode = AgentMode.Acp, keyEnv = "CURSOR_API_KEY")
        assertNull(example().copy(externalAgents = listOf(agent)).validate())
        for (bad in listOf("CURSOR-API-KEY", "1CURSOR", "sk-abc123", "", "CURSOR KEY")) {
            val m = example().copy(externalAgents = listOf(agent.copy(keyEnv = bad)))
            assertEquals(ManifestError.KeyEnv(bad), m.validate(), bad)
        }
        // 64 on its own, but not after `git-glance-`.
        val long = "c".repeat(64)
        assertEquals(
            ManifestError.ToolName(long),
            example().copy(externalAgents = listOf(agent.copy(name = long))).validate(),
        )
    }

    @Test
    fun aPackagePathRefusesEveryWayOutOfThePackage() {
        for (ok in listOf("a.png", "img/a.png", "./a.png")) assertTrue(isPackagePath(ok), ok)
        for (bad in listOf("", "/a.png", "../a.png", "a/../b.png", "a//b.png", "a\\b.png", "c:a.png")) {
            assertFalse(isPackagePath(bad), bad)
        }
    }

    private val rustAnalyzer =
        LanguageServerDecl(
            name = "rust-analyzer",
            languages = listOf("rust"),
            globs = listOf("**/*.rs"),
            command = "bin/rust-analyzer",
            args = listOf("--stdio"),
            env = mapOf("RUST_LOG" to "error"),
        )
    private val codelldb =
        DebugAdapterDecl("codelldb", languages = listOf("rust"), command = "bin/codelldb", args = listOf("--port", "0"))

    private fun ide() = example().copy(languageServers = listOf(rustAnalyzer), debugAdapters = listOf(codelldb))

    @Test
    fun theLanguageServerTablesDefaultToEmptyAndTheFullExampleValidates() {
        assertTrue(example().languageServers.isEmpty() && example().debugAdapters.isEmpty())
        assertNull(ide().validate())
    }

    @Test
    fun aServerOrAdapterNothingCanRouteToIsRejected() {
        val globsOnly = rustAnalyzer.copy(languages = emptyList())
        assertNull(ide().copy(languageServers = listOf(globsOnly)).validate(), "globs alone route a server")
        val none = globsOnly.copy(globs = emptyList())
        assertEquals(
            ManifestError.LanguageServerUnrouted("rust-analyzer"),
            ide().copy(languageServers = listOf(none)).validate(),
        )
        assertNull(
            ide().copy(languageServers = listOf(rustAnalyzer.copy(globs = emptyList()))).validate(),
            "languages alone route a server",
        )
        assertEquals(
            ManifestError.DebugAdapterUnrouted("codelldb"),
            ide().copy(debugAdapters = listOf(codelldb.copy(languages = emptyList()))).validate(),
        )
    }

    @Test
    fun aServerOrAdapterWithAnEmptyCommandIsRejected() {
        val servers = ide().copy(languageServers = listOf(LanguageServerDecl("x", command = "")))
        assertEquals(ManifestError.EmptyCommand("x"), servers.validate())
        val adapters = ide().copy(debugAdapters = listOf(DebugAdapterDecl("x", command = " ")))
        assertEquals(ManifestError.EmptyCommand("x"), adapters.validate())
    }

    @Test
    fun aBadEnvKeyOrADuplicateServerNameIsRejected() {
        val badEnv = ide().copy(languageServers = listOf(rustAnalyzer.copy(env = mapOf("RUST-LOG" to "error"))))
        assertEquals(ManifestError.EnvName("RUST-LOG"), badEnv.validate())
        val twice = ide().copy(languageServers = listOf(rustAnalyzer, rustAnalyzer))
        assertEquals(ManifestError.DuplicateLanguageServer("rust-analyzer"), twice.validate())
        val twiceDap = ide().copy(debugAdapters = listOf(codelldb, codelldb))
        assertEquals(ManifestError.DuplicateDebugAdapter("codelldb"), twiceDap.validate())
    }

    @Test
    fun errorsReadTheWayTheArchivesDid() {
        assertEquals("api = 2, but this host speaks api = 1", ManifestError.ApiMajor(2u).message)
        assertEquals("plugin id \"G\" must match ^[a-z][a-z0-9-]{1,23}$", ManifestError.Id("G").message)
        assertEquals("\"x\" does not fit [a-zA-Z0-9_-]{1,64} once prefixed", ManifestError.ToolName("x").message)
        assertEquals(
            "fs root \"/etc\" must be \$WORKSPACE, \$PLUGIN_DATA or a path inside them",
            ManifestError.FsRoot("/etc").message,
        )
        assertEquals("terminal capabilities need terminal in surfaces", ManifestError.SurfaceTable("terminal").message)
        assertEquals("\"a\\\"b\\n\" needs a non-empty command", ManifestError.EmptyCommand("a\"b\n").message)
    }
}
