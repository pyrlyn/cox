package cox.mcp

import cox.protocol.McpServerConfig
import cox.store.testkit.withHome
import cox.store.testkit.writeBytes
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.serialization.json.buildJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private fun stdio(command: String) = McpServerConfig(command = command)

private fun write(
    path: Path,
    text: String,
) = writeBytes(path, text.encodeToByteArray())

/** A folder of its own under the test's scratch home; the archive used one tempdir per role. */
private fun folder(
    root: Path,
    name: String,
): Path = Path(root, name).also { SystemFileSystem.createDirectories(it) }

/** No variable is set unless a test says so: discovery never reads the real environment. */
private val NO_ENV: (String) -> String? = { null }

/** Ported from the archive's `discovery.rs` unit tests and the discovery test in `tests/client.rs`. */
class DiscoveryTest {
    @Test
    fun clientEnvExpansionMatchesShellForms() {
        val env: (String) -> String? = { if (it == "TOKEN") "t0k" else null }
        assertEquals("Bearer t0k", expand("Bearer \${TOKEN}", env))
        assertEquals("x/t0k", expand("\${MISSING:-x}/\${TOKEN}", env))
        assertEquals("", expand("\${MISSING}", env))
        assertEquals("\${unterminated", expand("\${unterminated", env))
    }

    @Test
    fun projectMcpJsonShadowsPluginServer() =
        withHome { root ->
            val project = folder(root, "project")
            write(projectFile(project), """{"mcpServers":{"gh-tools":{"command":"project-server"}}}""")
            val found =
                discover(emptyMap(), project, null, NO_ENV)
                    .withPlugin("gh", listOf("tools" to stdio("plugin-server"), "other" to stdio("\${HOME}/x")))
            assertEquals(stdio("project-server"), found.servers["gh-tools"])
            assertEquals(".mcp.json", found.sources["gh-tools"])
            assertEquals("plugin:gh", found.sources["gh-other"])
            // A plugin's argv reaches the spawn exactly as approved.
            assertEquals(stdio("\${HOME}/x"), found.servers["gh-other"])
            assertTrue(found.notices.any { "gh-tools" in it }, found.notices.toString())
        }

    @Test
    fun clientDiscoveryPrefersConfigOverMcpJsonOverClaudeJson() =
        withHome { root ->
            val home = folder(root, "home")
            val project = folder(root, "project")
            val claude =
                buildJsonObject {
                    put(
                        "mcpServers",
                        json(
                            """{"a":{"command":"claude-a"},
                            "c":{"type":"http","url":"https://c/${'$'}{MCP_C_PATH:-mcp}"}}""",
                        ),
                    )
                    put(
                        "projects",
                        buildJsonObject {
                            put(
                                project.toString(),
                                json("""{"mcpServers":{"d":{"command":"claude-d"}}}"""),
                            )
                        },
                    )
                }
            write(Path(home, ".claude.json"), claude.toString())
            write(
                projectFile(project),
                """{"mcpServers":{"a":{"command":"json-a","args":["--token","${'$'}{COX_TEST_TOKEN}"]},
                "b":{"command":"json-b","env":{"K":"v"}}}}""",
            )
            val env: (String) -> String? = { if (it == "COX_TEST_TOKEN") "sekrit" else null }
            val found = discover(mapOf("b" to stdio("config-b")), project, home, env)
            assertTrue(found.notices.isEmpty(), found.notices.toString())
            assertEquals("json-a", found.servers.getValue("a").command)
            assertEquals(listOf("--token", "sekrit"), found.servers.getValue("a").args)
            assertEquals("config-b", found.servers.getValue("b").command)
            assertTrue(
                found.servers
                    .getValue("b")
                    .env
                    .isEmpty(),
            )
            assertEquals("https://c/mcp", found.servers.getValue("c").url)
            assertEquals("claude-d", found.servers.getValue("d").command)
            assertEquals(".mcp.json", found.sources["a"])
            assertEquals("config", found.sources["b"])
            assertEquals("~/.claude.json", found.sources["c"])

            val broken = folder(root, "broken")
            write(projectFile(broken), "{")
            val none = discover(emptyMap(), broken, null, NO_ENV)
            assertTrue(none.servers.isEmpty())
            assertEquals(1, none.notices.size)
        }
}
