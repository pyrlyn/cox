package cox.acp

import cox.core.MemoryStore
import cox.core.Session
import cox.core.SessionSetup
import cox.jsonrpc.ChannelTransport
import cox.jsonrpc.Peer
import cox.jsonrpc.RequestHandler
import cox.jsonrpc.RpcError
import cox.jsonrpc.RpcException
import cox.jsonrpc.obj
import cox.jsonrpc.text
import cox.protocol.Concurrency
import cox.protocol.Config
import cox.protocol.CoreConfig
import cox.protocol.PermissionsConfig
import cox.protocol.Risk
import cox.protocol.Tool
import cox.protocol.ToolCx
import cox.protocol.ToolOutput
import cox.protocol.ToolSpec
import cox.protocol.stringOrNull
import cox.provider.testkit.Scenario
import cox.provider.testkit.Scripted
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// ACP conformance: a client talks to this server over an in-process channel pair; a scripted prompt completes, and
// a permission round-trip allows the turn. The archive drove the reference Rust SDK client; no Kotlin SDK client
// runs on the native targets, so this client is the same JSON-RPC peer the server uses, speaking the wire shapes.

private const val CWD = "/tmp/cox-acp"

/** Read-only stub: answers with `input.text`. */
private object Echo : Tool {
    override val spec =
        ToolSpec(
            "echo",
            "echo",
            buildJsonObject { put("type", "object") },
            deferred = false,
            Risk.READ_ONLY,
            Concurrency.PARALLEL,
        )

    override fun subject(input: JsonElement): String = input.stringOrNull("text").orEmpty()

    override suspend fun call(
        input: JsonElement,
        cx: ToolCx,
    ): ToolOutput = ToolOutput(subject(input), isError = false)
}

/** Scripted cox sessions for the server side. */
private class TestFactory(
    private val scenario: String,
    private val ask: List<String>,
) : SessionFactory {
    override suspend fun create(request: FactoryRequest): Hosted {
        val config =
            Config(
                core = CoreConfig(workspaceRoots = listOf(request.cwd)),
                permissions = PermissionsConfig(ask = ask, importClaudeSettings = false),
            )
        val store = MemoryStore()
        val provider = Scripted(Scenario.parse(scenario))
        return Hosted(Session.open(SessionSetup(config, provider, listOf(Echo), store, store, request.cwd)))
    }
}

/** The client's side: every `sessionUpdate` kind and the text it carried, and an allow for every permission ask. */
private class ConformanceClient : RequestHandler {
    val kinds = ArrayList<String>()
    val text = StringBuilder()

    override suspend fun handle(
        method: String,
        params: JsonObject?,
    ): JsonElement {
        if (method != Methods.REQUEST_PERMISSION) throw RpcException(RpcError(RpcError.METHOD_NOT_FOUND, method))
        kinds += "request_permission"
        return buildJsonObject {
            putJsonObject("outcome") {
                put("outcome", "selected")
                put("optionId", "allow")
            }
        }
    }

    override suspend fun notified(
        method: String,
        params: JsonObject?,
    ) {
        val update = params?.takeIf { method == Methods.SESSION_UPDATE }?.obj("update") ?: return
        update.text(Updates.KIND)?.let { kinds += it }
        update.obj("content")?.text("text")?.let { text.append(it) }
    }
}

/** Serves [factory] and drives one prompt of [prompt] through it; the prompt's stop reason. */
private suspend fun TestScope.runPrompt(
    factory: SessionFactory,
    client: ConformanceClient,
    prompt: String,
): String {
    val (serverEnd, clientEnd) = ChannelTransport.pair()
    backgroundScope.launch { AcpServer(factory).serve(serverEnd) }
    val peer = Peer(clientEnd, backgroundScope, client, Methods.CANCEL_REQUEST)
    peer.start()
    peer.request(
        Methods.INITIALIZE,
        buildJsonObject {
            put("protocolVersion", PROTOCOL_VERSION)
            put("clientCapabilities", JsonObject(emptyMap()))
        },
    )
    val created =
        peer.request(
            Methods.SESSION_NEW,
            buildJsonObject {
                put("cwd", CWD)
                put("mcpServers", JsonArray(emptyList()))
            },
        )
    val session = (created as JsonObject).text("sessionId").orEmpty()
    val answer =
        peer.request(
            Methods.SESSION_PROMPT,
            buildJsonObject {
                put("sessionId", session)
                put("prompt", buildJsonArray { add(textBlock(prompt)) })
            },
        )
    peer.close()
    return (answer as JsonObject).text("stopReason").orEmpty()
}

class ConformanceTest {
    @Test
    fun acpScriptedPromptCompletes() =
        runTest {
            val client = ConformanceClient()
            val factory = TestFactory("""{"turn": [{"text": "hello from acp"}]}""", emptyList())
            val stop = runPrompt(factory, client, "hi")
            assertTrue("hello from acp" in client.text, client.text.toString())
            assertTrue(Updates.AGENT_MESSAGE in client.kinds, client.kinds.toString())
            assertEquals("end_turn", stop)
        }

    @Test
    fun acpPermissionRoundTripAllowsTheTurn() =
        runTest {
            val scenario =
                """{"turn": [{"text": "calling", "tool_calls": [{"name": "echo", "input": {"text": "hi"}}]},
                   {"text": "done"}]}"""
            val client = ConformanceClient()
            val stop = runPrompt(TestFactory(scenario, listOf("echo(hi)")), client, "go")
            assertTrue("request_permission" in client.kinds, "client saw no request_permission: ${client.kinds}")
            assertTrue(Updates.TOOL_CALL in client.kinds, client.kinds.toString())
            assertTrue(Updates.TOOL_CALL_UPDATE in client.kinds, client.kinds.toString())
            assertTrue("done" in client.text, client.text.toString())
            assertEquals("end_turn", stop)
        }
}
