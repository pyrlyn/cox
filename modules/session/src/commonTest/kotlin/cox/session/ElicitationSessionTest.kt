package cox.session

import cox.jsonrpc.ChannelTransport
import cox.jsonrpc.Peer
import cox.jsonrpc.RpcTransport
import cox.jsonrpc.obj
import cox.jsonrpc.text
import cox.mcp.Launcher
import cox.mcp.McpPlatform
import cox.mcp.MemorySecrets
import cox.mcp.PROTOCOL_VERSION
import cox.mcp.Redirects
import cox.protocol.Config
import cox.protocol.Decision
import cox.protocol.Event
import cox.protocol.McpConfig
import cox.protocol.McpServerConfig
import cox.protocol.Submission
import cox.provider.Credentials
import cox.provider.testkit.FakeTransport
import cox.provider.testkit.Scenario
import cox.provider.testkit.Scripted
import cox.sandbox.testkit.FakeHost
import cox.store.testkit.withHome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.io.files.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private const val CALL_THEN_DONE =
    """{"turn":[{"tool_calls":[{"name":"mcp__forms__ask","input":{}}]},{"text":"done"}]}"""

private const val TOOLS = """{"tools":[{"name":"ask","description":"asks the person","inputSchema":{}}]}"""

/** A one-field form whose message tries to clear the screen. */
private const val FORM =
    """{"mode":"form","message":"\u001b[2JSign up","requestedSchema":{"type":"object",
    "properties":{"name":{"type":"string"}},"required":["name"]}}"""

private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

/**
 * The server `forms`, which sends [FORM] to the client: when its tool is called, or with [early] as soon as its tools
 * are listed, which is before the session exists.
 */
private class FormServer(
    private val scope: CoroutineScope,
    private val early: Boolean,
) : Launcher {
    /** What the client declared at the handshake. */
    val capabilities = CompletableDeferred<JsonObject?>()

    /** The client's answer to the form. */
    val answer = CompletableDeferred<JsonObject>()
    private lateinit var peer: Peer

    override fun launch(
        command: String,
        args: List<String>,
        env: Map<String, String>,
    ): RpcTransport {
        val (client, server) = ChannelTransport.pair()
        peer = Peer(server, scope, { method, params -> handle(method, params) }).also { it.start() }
        return client
    }

    private suspend fun handle(
        method: String,
        params: JsonObject?,
    ): JsonElement =
        when (method) {
            "initialize" -> {
                capabilities.complete(params?.obj("capabilities"))
                json(
                    """{"protocolVersion":"$PROTOCOL_VERSION","capabilities":{"tools":{}},
                    "serverInfo":{"name":"forms","version":"0"}}""",
                )
            }

            "tools/list" -> {
                json(TOOLS).also { if (early) scope.launch { elicit() } }
            }

            else -> {
                elicit()
                json("""{"content":[{"type":"text","text":"${answer.await().text("action")}"}]}""")
            }
        }

    private suspend fun elicit() {
        answer.complete(peer.request("elicitation/create", json(FORM)).jsonObject)
    }
}

/** An MCP server's elicitation in an opened session, from the server's request to the surface's answer and back. */
class ElicitationSessionTest {
    /**
     * Opens a session on [server], with a person at the surface when [asks], and returns its events. The person
     * approves every call, types a name and then sends the form. Without [turn] no turn runs.
     */
    private suspend fun run(
        server: FormServer,
        home: Path,
        asks: Boolean,
        turn: Boolean,
    ): List<Event> {
        val config = Config(mcp = McpConfig(servers = mapOf("forms" to McpServerConfig("forms", sandbox = false))))
        val stand = StandIns(provider = Scripted(Scenario.parse(CALL_THEN_DONE)), asks = asks)
        val spec = SessionSpec(config, Places("/work", home), standIns = stand)
        val machine = Machine(FakeTransport(), parser = null, host = FakeHost.MAC, files = null, shell = null)
        val platform = McpPlatform(server, FakeTransport(), Redirects { error("no login here") }, emptyMap())
        val seen = mutableListOf<Event>()
        coroutineScope {
            val host = McpHost(platform, MemorySecrets())
            val opened = openSession(spec, machine, Credentials({ null }, { null }), this, host)
            launch {
                for (event in opened.session.events) {
                    seen += event
                    when (event) {
                        is Event.ApprovalRequired -> Submission.Approve(event.call.id, Decision.Allow)
                        is Event.QuestionAsked -> Submission.Answer(event.callId, event.options.firstOrNull() ?: "Ada")
                        else -> null
                    }?.let { opened.session.submit(it) }
                }
            }
            if (turn) opened.session.submit(Submission.UserTurn("sign me up", emptyList(), confirmThink = false))
            server.answer.await()
            opened.close()
        }
        return seen
    }

    // The client's deadlines run on the real clock, so the server's coroutines are not raced by virtual time.
    private fun real(
        early: Boolean = false,
        test: suspend (FormServer, Path) -> Unit,
    ) = withHome { home ->
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            withContext(Dispatchers.Default) { test(FormServer(scope, early), home) }
        } finally {
            scope.cancel()
        }
    }

    private fun List<Event>.questions() = filterIsInstance<Event.QuestionAsked>()

    @Test
    fun aServersFormIsAskedOnTheSurfaceInTheServersName() =
        real { server, home ->
            val seen = run(server, home, asks = true, turn = true)
            assertNotNull(server.capabilities.await()?.obj("elicitation"))
            assertEquals(json("""{"action":"accept","content":{"name":"Ada"}}"""), server.answer.await())
            assertEquals(listOf("mcp:forms", "mcp:forms"), seen.questions().map { it.source?.agent })
            // The server wrote the message: what it put in to drive the terminal is gone.
            assertTrue(seen.questions().all { it.question.startsWith("Sign up") }, "${seen.questions()}")
            val result = seen.filterIsInstance<Event.ToolCallDone>().single().result
            assertEquals("accept", result.visible)
        }

    @Test
    fun aQuestionRaisedBeforeTheSessionExistsWaitsForItAndNeedsNoTurn() =
        real(early = true) { server, home ->
            val seen = run(server, home, asks = true, turn = false)
            assertEquals("accept", server.answer.await().text("action"))
            assertEquals(2, seen.questions().size, "the name, then the review")
        }

    /** Ported from `headless_open_passes_no_asker`, held to what the server sees. */
    @Test
    fun withNobodyAtTheSurfaceNoServerMayElicit() =
        real { server, home ->
            val seen = run(server, home, asks = false, turn = true)
            assertEquals(JsonObject(emptyMap()), server.capabilities.await())
            assertEquals("decline", server.answer.await().text("action"))
            assertTrue(seen.questions().isEmpty(), "${seen.questions()}")
        }
}
