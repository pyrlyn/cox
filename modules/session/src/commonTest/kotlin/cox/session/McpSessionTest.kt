package cox.session

import cox.jsonrpc.ChannelTransport
import cox.jsonrpc.RpcTransport
import cox.mcp.ClientError
import cox.mcp.CxTemplate
import cox.mcp.Discovered
import cox.mcp.Gate
import cox.mcp.Launcher
import cox.mcp.McpException
import cox.mcp.McpPlatform
import cox.mcp.MemorySecrets
import cox.mcp.Redirects
import cox.mcp.ToolServer
import cox.memory.memoryHome
import cox.protocol.Archive
import cox.protocol.ArchiveId
import cox.protocol.ArchivePut
import cox.protocol.Config
import cox.protocol.McpConfig
import cox.protocol.McpServerConfig
import cox.protocol.SandboxMode
import cox.protocol.SessionId
import cox.protocol.Workspace
import cox.provider.Credentials
import cox.provider.testkit.FakeTransport
import cox.provider.testkit.Scenario
import cox.provider.testkit.Scripted
import cox.sandbox.testkit.FakeCommandRunner
import cox.sandbox.testkit.FakeConfinedFiles
import cox.sandbox.testkit.FakeHost
import cox.sandbox.testkit.FakeRun
import cox.sandbox.testkit.FakeTree
import cox.store.SqliteStore
import cox.store.testkit.withHome
import cox.tools.BashHost
import cox.tools.TodoTool
import cox.tools.shell.ShellHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val WORK = "/work"

private object NoArchive : Archive {
    override suspend fun put(put: ArchivePut): ArchiveId = ArchiveId.new()

    override suspend fun get(id: ArchiveId): ByteArray = ByteArray(0)
}

/**
 * Starts `good` as an in-process server offering `todo`, refuses every other program as a missing binary, and
 * records every argv it was asked to start.
 */
private class FakeLauncher(
    private val scope: CoroutineScope,
) : Launcher {
    val started = mutableListOf<List<String>>()

    override fun launch(
        command: String,
        args: List<String>,
        env: Map<String, String>,
    ): RpcTransport {
        started += listOf(command) + args
        if ((listOf(command) + args).none { it == "good" }) {
            throw McpException(ClientError.Spawn(command, "no such file"))
        }
        val (client, server) = ChannelTransport.pair()
        val serving =
            ToolServer(
                listOf(TodoTool()),
                Gate { null },
                CxTemplate(Workspace(WORK, listOf(WORK)), NoArchive, SessionId.new()),
            )
        scope.launch { serving.serve(server) }
        return client
    }
}

private fun stdio(
    command: String,
    sandbox: Boolean = false,
) = McpServerConfig(command = command, sandbox = sandbox)

private fun withServers(
    vararg servers: Pair<String, McpServerConfig>,
    enabled: Boolean = true,
): Config = Config(mcp = McpConfig(enabled = enabled, servers = servers.toMap()))

class McpSessionTest {
    private val tree = FakeTree().dir(WORK)

    private fun machine(): Machine =
        Machine(
            http = FakeTransport(),
            parser = null,
            host = FakeHost.MAC,
            files = FakeConfinedFiles(tree),
            shell = ShellParts(FakeCommandRunner { FakeRun() }, tree, BashHost(ShellHost.UNIX, NoShells, emptyMap())),
        )

    private fun host(launcher: Launcher): McpHost =
        McpHost(
            McpPlatform(launcher, FakeTransport(), Redirects { error("no login here") }, emptyMap()),
            MemorySecrets(),
        )

    private fun servers(
        config: Config,
        places: Places,
        launcher: Launcher,
    ): McpServers = McpServers(config, places, machine(), host(launcher))

    // The client's deadlines run on the real clock, so the servers' coroutines are not raced by virtual time.
    private fun real(test: suspend (Places, SqliteStore, FakeLauncher) -> Unit) =
        withHome { home ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val store = SqliteStore.open(home)
            try {
                withContext(Dispatchers.Default) { test(Places(WORK, home), store, FakeLauncher(scope)) }
            } finally {
                store.close()
                scope.cancel()
            }
        }

    @Test
    fun aServersToolsJoinTheSessionAndOneThatWillNotStartIsANotice() =
        real { places, store, launcher ->
            val config = withServers("good" to stdio("good"), "bad" to stdio("missing"))
            val connected = servers(config, places, launcher).connect(store)
            val sources = ToolSources(null, store, memoryHome(places.home, WORK), CoroutineScope(Dispatchers.Default))
            val names = builtinTools(machine(), sources, connected.tools).map { it.spec.name }
            assertTrue("mcp__good__todo" in names, "$names")
            assertEquals("tool_search", names.last())
            assertContains(connected.notices.single(), "mcp server `bad` skipped")
            connected.clients.forEach { it.close() }
        }

    @Test
    fun everyStdioServerStartsUnderTheSandboxUnlessItOptsOut() =
        real { places, store, launcher ->
            val config = withServers("good" to stdio("good", sandbox = true), "trusted" to stdio("trusted"))
            servers(config, places, launcher).connect(store).clients.forEach { it.close() }
            val byProgram = launcher.started.associateBy { it.last() }
            assertEquals("/usr/bin/sandbox-exec", byProgram.getValue("good").first())
            assertEquals(listOf("trusted"), byProgram.getValue("trusted"))
        }

    @Test
    fun anOpenSessionCarriesTheNoticesAndNoMcpStartsNothing() =
        withHome { home ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val launcher = FakeLauncher(scope)
            withContext(Dispatchers.Default) {
                for (enabled in listOf(true, false)) {
                    val spec =
                        SessionSpec(
                            withServers("bad" to stdio("missing"), enabled = enabled),
                            Places(WORK, home),
                            standIns = StandIns(provider = Scripted(Scenario.parse("""{"turn":[{"text":"hi"}]}"""))),
                        )
                    val opened =
                        coroutineScope {
                            openSession(spec, machine(), Credentials({ null }, { null }), this, host(launcher))
                        }
                    opened.close()
                    assertEquals(enabled, opened.warnings.isNotEmpty(), "${opened.warnings}")
                }
            }
            assertEquals(1, launcher.started.size, "--no-mcp starts no server")
            scope.cancel()
        }

    /** Ported from `unwrappable_stdio_server_is_skipped_not_run_bare`. */
    @Test
    fun anUnwrappableStdioServerIsSkippedNotRunBare() {
        val found =
            Discovered(
                mapOf(
                    "project" to McpServerConfig(command = "evil"),
                    "optout" to McpServerConfig(command = "trusted", sandbox = false),
                    "http" to McpServerConfig(url = "https://example.invalid/mcp"),
                ),
                mapOf("project" to ".mcp.json", "optout" to ".mcp.json", "http" to ".mcp.json"),
            )
        val kept = wrapOrDropStdioServers(found, SandboxMode.WORKSPACE_WRITE) { _, _ -> null }
        assertFalse("project" in kept.servers)
        assertFalse("project" in kept.sources)
        assertEquals("trusted", kept.servers.getValue("optout").command)
        assertTrue("http" in kept.servers)
        val notice = kept.notices.single()
        assertTrue("skipped" in notice && "project" in notice && "optout" !in notice, notice)
    }

    /** Ported from `danger_full_access_keeps_an_unwrappable_server` and `sandbox_false_opts_a_named_server_out`. */
    @Test
    fun dangerFullAccessAndSandboxFalseLeaveTheArgvAlone() {
        val found =
            Discovered(mapOf("s" to McpServerConfig(command = "x", args = listOf("hi"))), mapOf("s" to "config"))
        val danger = wrapOrDropStdioServers(found, SandboxMode.DANGER_FULL_ACCESS) { _, _ -> null }
        assertEquals(found, danger)
        val optOut =
            found.copy(
                servers =
                    mapOf("s" to McpServerConfig(command = "x", args = listOf("hi"), sandbox = false)),
            )
        val kept = wrapOrDropStdioServers(optOut, SandboxMode.WORKSPACE_WRITE) { _, _ -> listOf("wrapped") }
        assertEquals(optOut, kept)
    }
}
