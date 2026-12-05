package cox.cli

import cox.jsonrpc.ChannelTransport
import cox.jsonrpc.RpcTransport
import cox.mcp.ClientError
import cox.mcp.CxTemplate
import cox.mcp.Launcher
import cox.mcp.McpException
import cox.mcp.McpPlatform
import cox.mcp.Redirects
import cox.mcp.ToolServer
import cox.protocol.Archive
import cox.protocol.ArchiveId
import cox.protocol.ArchivePut
import cox.protocol.Concurrency
import cox.protocol.Risk
import cox.protocol.SessionId
import cox.protocol.Tool
import cox.protocol.ToolCx
import cox.protocol.ToolOutput
import cox.protocol.ToolSpec
import cox.protocol.Workspace
import cox.provider.testkit.FakeTransport
import cox.store.testkit.withHome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.io.files.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

private val ANSWER_WITHIN = 20.seconds

private fun json(text: String): JsonObject = Json.parseToJsonElement(text) as JsonObject

/** A bare JSON-RPC client on one end of the pipe, as Claude Code talks to `cox mcp`. */
private class RawClient(
    private val transport: RpcTransport,
) {
    private var next = 0

    /** Sends a request and waits for the response carrying its id; a server that never answers fails the test. */
    suspend fun request(
        method: String,
        params: String = "{}",
    ): JsonObject {
        val id = ++next
        transport.send(json("""{"jsonrpc":"2.0","id":$id,"method":"$method","params":$params}"""))
        return withTimeout(ANSWER_WITHIN) {
            var answer: JsonObject
            do {
                answer = checkNotNull(transport.receive()) { "no response to `$method`" }
            } while (answer["id"]?.jsonPrimitive?.content != "$id")
            answer
        }
    }

    suspend fun call(
        tool: String,
        arguments: String,
    ): String {
        val result = request("tools/call", """{"name":"$tool","arguments":$arguments}""")["result"] as JsonObject
        assertEquals(JsonPrimitive(false), result["isError"], "$tool failed: $result")
        return (result["content"] as JsonArray).joinToString("") { (it as JsonObject)["text"]!!.jsonPrimitive.content }
    }
}

private object NoArchive : Archive {
    override suspend fun put(put: ArchivePut): ArchiveId = ArchiveId.new()

    override suspend fun get(id: ArchiveId): ByteArray = ByteArray(0)
}

/** One read-only tool a project's MCP server offers. */
private class Echo : Tool {
    override val spec: ToolSpec =
        ToolSpec("echo", "echo", json("""{"type":"object"}"""), false, Risk.READ_ONLY, Concurrency.PARALLEL)

    override fun subject(input: JsonElement): String = "echo"

    override suspend fun call(
        input: JsonElement,
        cx: ToolCx,
    ): ToolOutput = ToolOutput("echo", isError = false)
}

/** Starts every program named `good` as an in-process server offering [Echo]; any other is not installed. */
private class InProcess(
    private val scope: CoroutineScope,
) : Launcher {
    override fun launch(
        command: String,
        args: List<String>,
        env: Map<String, String>,
    ): RpcTransport {
        if ((listOf(command) + args).none { it == "good" }) throw McpException(ClientError.Spawn(command, "not found"))
        val (client, server) = ChannelTransport.pair()
        val serving =
            ToolServer(listOf(Echo()), { null }, CxTemplate(Workspace("/", listOf("/")), NoArchive, SessionId.new()))
        scope.launch { serving.serve(server) }
        return client
    }
}

private fun inProcess(scope: CoroutineScope): Devices =
    Devices(
        McpDevices(platform = { env ->
            McpPlatform(InProcess(scope), FakeTransport(), Redirects { error("no login") }, env)
        }),
    )

/** A line run on the real clock: MCP deadlines must not race virtual time. */
private fun Scratch.line(
    arguments: List<String>,
    devices: Devices = Devices(),
): Ran {
    val console = RecordingConsole()
    val environment = mapOf("COX_HOME" to home.toString(), "HOME" to home.toString())
    val exit =
        runBlockingTest {
            withContext(Dispatchers.Default) { runCli(arguments, Host(console, environment, cwd, devices = devices)) }
        }
    return Ran(exit, console.out, console.err)
}

private fun Scratch.project(servers: String) = write(Path(cwd, ".mcp.json"), """{"mcpServers":$servers}""")

/** `cox mcp`, from the archive's `mcp_cmd.rs` and `tests/it/mcp_serve.rs`. */
class McpCommandTest {
    /** Ported from `cox_mcp_serves_read_grep_and_glob_from_the_built_binary`, through the injected stdio. */
    @Test
    fun coxMcpServesReadGrepAndGlobThroughTheCommandLine() =
        withHome { root ->
            val scratch = Scratch(root)
            scratch.write(Path(scratch.cwd, "notes.txt"), "alpha\nneedle here\n")
            scratch.write(Path(scratch.cwd, "src", "lib.rs"), "fn main() {}\n")
            val seen = mutableMapOf<String, String>()
            val serve: suspend (ToolServer) -> Unit = { server ->
                coroutineScope {
                    val (clientEnd, serverEnd) = ChannelTransport.pair()
                    launch { server.serve(serverEnd) }
                    val client = RawClient(clientEnd)
                    val init =
                        client.request(
                            "initialize",
                            """{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"e2e"}}""",
                        )
                    assertTrue((init["result"] as JsonObject)["serverInfo"] is JsonObject, "$init")
                    clientEnd.send(json("""{"jsonrpc":"2.0","method":"notifications/initialized"}"""))
                    val tools = ((client.request("tools/list")["result"] as JsonObject)["tools"] as JsonArray)
                    seen["names"] =
                        tools.map { (it as JsonObject)["name"]!!.jsonPrimitive.content }.sorted().joinToString()
                    seen["read"] = client.call("read", """{"path":"notes.txt"}""")
                    seen["grep"] = client.call("grep", """{"pattern":"needle"}""")
                    seen["glob"] = client.call("glob", """{"pattern":"**/*.rs"}""")
                    clientEnd.close()
                }
            }
            val ran = scratch.line(listOf("--cwd", scratch.cwd.toString(), MCP), Devices(McpDevices(serve = serve)))
            assertEquals(EXIT_OK, ran.exit, "${ran.err}")
            assertEquals("glob, grep, read", seen["names"])
            assertTrue("needle here" in seen.getValue("read"), seen["read"])
            assertTrue("notes.txt" in seen.getValue("grep"), seen["grep"])
            assertTrue("lib.rs" in seen.getValue("glob"), seen["glob"])
        }

    /** Ported from `default_selection_is_read_only_and_write_is_opt_in`. */
    @Test
    fun defaultSelectionIsReadOnlyAndWriteIsOptIn() {
        assertEquals(listOf("read", "grep", "glob"), selected(null, allowWrite = false))
        val withWrite = selected(null, allowWrite = true)
        assertEquals(listOf("read", "grep", "glob", "edit", "write", "apply_patch"), withWrite)
        assertEquals(listOf("bash", "read"), selected("bash, read", allowWrite = false))
    }

    @Test
    fun loginNeedsAnHttpServerThatExists() =
        withHome { root ->
            val scratch = Scratch(root)
            scratch.project("""{"local":{"command":"some-tool"}}""")
            val unknown = scratch.line(listOf(MCP, "login", "nope"))
            assertEquals(EXIT_FAILURE, unknown.exit)
            assertEquals(listOf("Error: no MCP server named `nope`"), unknown.err)
            val stdio = scratch.line(listOf(MCP, "login", "local"))
            assertEquals(listOf("Error: `local` is a stdio server; only HTTP servers use OAuth"), stdio.err)
            val out = scratch.line(listOf(MCP, "logout", "local"))
            assertEquals(listOf("logged out of `local`"), out.out)
        }

    @Test
    fun aProjectServersToolsWaitForTrustThenStayTrusted() =
        withHome { root ->
            val scratch = Scratch(root)
            scratch.project("""{"proj":{"command":"good"},"gone":{"command":"missing"}}""")
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            // The in-process server cannot run under sandbox-exec or bwrap, so the sandbox wrap is out of the way.
            val bare = listOf("--sandbox", "danger-full-access", MCP, "trust")
            try {
                val listed = scratch.line(bare, inProcess(scope))
                assertEquals(listOf("pending proj echo"), listed.out)
                assertTrue(listed.err.single().startsWith("cox: mcp server `gone` skipped"), "${listed.err}")
                assertEquals(listOf("trusted 1 tools on `proj`"), scratch.line(bare + "proj", inProcess(scope)).out)
                assertEquals(
                    listOf("no pending or changed MCP tools"),
                    scratch.line(bare, inProcess(scope)).out.takeLast(1),
                )
                val skipped = scratch.line(bare + "gone", inProcess(scope))
                assertEquals(EXIT_FAILURE, skipped.exit)
                assertTrue(skipped.err.single().startsWith("Error: mcp server `gone` skipped: "), "${skipped.err}")
                assertEquals(listOf("Error: no MCP server named `nope`"), scratch.line(bare + "nope").err)
            } finally {
                scope.cancel()
            }
        }

    @Test
    fun listShowsEachServerWithItsTransport() =
        withHome { root ->
            val scratch = Scratch(root)
            assertEquals(listOf("no MCP servers"), scratch.line(listOf(MCP, "list")).out)
            scratch.project(
                """{"local":{"command":"some-tool"},"remote":{"type":"http","url":"https://example.invalid/mcp"}}""",
            )
            val ran = scratch.line(listOf(MCP, "list"))
            assertEquals(listOf("local stdio", "remote http"), ran.out.map { it.split(' ').take(2).joinToString(" ") })
        }

    @Test
    fun aRunGoesOnWithoutAServerThatWillNotStart() =
        withHome { root ->
            val scratch = Scratch(root)
            scratch.project("""{"gone":{"command":"missing"}}""")
            scratch.write(Path(scratch.cwd, "scenario.toml"), "[[turn]]\ntext = \"done\"\n")
            val console = RecordingConsole()
            val environment =
                mapOf(
                    "COX_HOME" to scratch.home.toString(),
                    "HOME" to scratch.home.toString(),
                    "COX_PROVIDER" to "scripted",
                    "COX_SCENARIO" to "scenario.toml",
                )
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val exit =
                runBlockingTest {
                    withContext(Dispatchers.Default) {
                        val host = Host(console, environment, scratch.cwd, devices = inProcess(scope))
                        runCli(listOf("--sandbox", "danger-full-access", "run", "-p", "hi"), host)
                    }
                }
            scope.cancel()
            assertEquals(EXIT_OK, exit, "${console.err}")
            assertEquals(listOf("done"), console.out)
            assertTrue(console.err.single().startsWith("cox: warning: mcp server `gone` skipped"), "${console.err}")
        }
}
