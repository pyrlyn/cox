package cox.mcp

import cox.protocol.Archive
import cox.protocol.ArchiveId
import cox.protocol.ArchivePut
import cox.protocol.CallId
import cox.protocol.Concurrency
import cox.protocol.Risk
import cox.protocol.SessionId
import cox.protocol.Tool
import cox.protocol.ToolCx
import cox.protocol.ToolOutput
import cox.protocol.ToolSpec
import cox.protocol.Workspace
import cox.protocol.stringOrNull
import cox.provider.HttpCall
import cox.provider.HttpReply
import cox.provider.HttpTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlin.test.assertEquals
import kotlin.time.Duration

// Test doubles every MCP test shares: an in-memory transport pair, a server built from a handler, a person who
// answers questions, a scripted HTTP world and a browser.

internal fun json(text: String): JsonObject = Json.parseToJsonElement(text) as JsonObject

internal object NoArchive : Archive {
    override suspend fun put(put: ArchivePut): ArchiveId = ArchiveId.new()

    override suspend fun get(id: ArchiveId): ByteArray = ByteArray(0)
}

internal const val WS = "/tmp"

internal val WORKSPACE = Workspace(cwd = WS, roots = listOf(WS))

internal fun cx(): ToolCx = ToolCx(SessionId.new(), CallId.new(), WORKSPACE, NoArchive, output = {})

internal val EMPTY = JsonObject(emptyMap())

/** The archive's `Echo` tool: `echo: <text>`, read-only. */
internal class Echo(
    private val risk: Risk = Risk.READ_ONLY,
) : Tool {
    override val spec: ToolSpec =
        ToolSpec(
            name = if (risk == Risk.READ_ONLY) "echo" else "touch",
            description = "echo",
            inputSchema = json("""{"type":"object","properties":{"text":{"type":"string"}}}"""),
            deferred = false,
            risk = risk,
            concurrency = Concurrency.PARALLEL,
        )

    override fun subject(input: JsonElement): String = input.stringOrNull("text").orEmpty()

    override suspend fun call(
        input: JsonElement,
        cx: ToolCx,
    ): ToolOutput {
        check(risk == Risk.READ_ONLY) { "the gate must stop a write before it runs" }
        return ToolOutput("echo: ${subject(input)}", isError = false)
    }
}

/** Two transports joined back to back, the in-memory duplex the archive's tests used. */
internal fun memoryPair(): Pair<McpTransport, McpTransport> {
    val toServer = Channel<JsonObject>(Channel.UNLIMITED)
    val toClient = Channel<JsonObject>(Channel.UNLIMITED)
    return ChannelTransport(toClient, toServer) to ChannelTransport(toServer, toClient)
}

private class ChannelTransport(
    private val inbox: Channel<JsonObject>,
    private val outbox: Channel<JsonObject>,
) : McpTransport {
    override suspend fun send(message: JsonObject) {
        try {
            outbox.send(message)
        } catch (_: ClosedSendChannelException) {
            throw ClosedException()
        }
    }

    override suspend fun receive(): JsonObject? = inbox.receiveCatching().getOrNull()

    override suspend fun close() {
        inbox.close()
        outbox.close()
    }
}

/**
 * An MCP server made of a handler: it answers `initialize` itself (recording the client's capabilities) and hands
 * every other request to [handle], which can call the client back through [peer].
 */
internal class TestServer(
    private val transport: McpTransport,
    private val capabilities: JsonObject = json("""{"tools":{}}"""),
    private val handle: suspend TestServer.(String, JsonObject?) -> JsonElement,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** What the client declared at the handshake. */
    var clientCapabilities: JsonObject? = null

    val peer: Peer =
        Peer(transport, scope) { method, params ->
            if (method == "initialize") {
                clientCapabilities = params?.obj("capabilities")
                json(
                    """{"protocolVersion":"$PROTOCOL_VERSION","capabilities":$capabilities,
                    "serverInfo":{"name":"t","version":"0"}}""",
                )
            } else {
                handle(method, params)
            }
        }.also { it.start() }

    /** The archive's `task.abort()`: the server is gone, its end of the connection with it. */
    suspend fun kill() {
        transport.close()
        scope.cancel()
    }
}

internal fun toolsList(vararg tools: String): JsonObject = json("""{"tools":[${tools.joinToString(",")}]}""")

internal fun textResult(text: String): JsonObject =
    buildJsonObject {
        put("content", Json.parseToJsonElement("""[{"type":"text","text":${JsonPrimitive(text)}}]"""))
    }

/** The person at the surface: answers each question in turn after [delay]; `null` dismisses it, as Esc would. */
internal class Person(
    private val answers: List<String?>,
    private val delay: Duration = Duration.ZERO,
    private val server: String = "e",
) : Asker {
    val seen = mutableListOf<String>()
    private var next = 0

    override suspend fun ask(ask: Ask): String? {
        assertEquals(server, ask.server)
        seen += ask.question
        delay(delay)
        // Once the person has nothing more to say, nobody listens: the same as a dismissed question.
        return answers.getOrNull(next++)
    }
}

/** One scripted HTTP answer. */
internal class Answer(
    val status: Int,
    val body: String = "",
    val headers: Map<String, String> = emptyMap(),
)

/** An HTTP world that answers each call through [route]; every call is kept. */
internal class RoutedHttp(
    private val route: (HttpCall) -> Answer,
) : HttpTransport {
    val calls = mutableListOf<HttpCall>()

    override suspend fun <T> exchange(
        call: HttpCall,
        read: suspend (HttpReply) -> T,
    ): T {
        calls += call
        val answer = route(call)
        return read(HttpReply(answer.status, answer.headers, flowOf(answer.body.encodeToByteArray())))
    }
}

internal fun HttpCall.header(name: String): String? =
    headers
        .firstOrNull {
            it.name.equals(name, ignoreCase = true)
        }?.value

/**
 * Redirect listeners a test plays the browser for: [browse] reads the authorization URL as a browser would and sends
 * the callback request to the listener that is open.
 */
internal class FakeRedirects : Redirects {
    private val requests = Channel<String>(Channel.UNLIMITED)

    override suspend fun open(state: String): RedirectListener =
        object : RedirectListener {
            override val redirectUri = "http://127.0.0.1:1$CALLBACK_PATH"

            override suspend fun query(): String {
                while (true) {
                    val verdict = judge(requests.receive(), state)
                    if (verdict is Callback.Accept) return verdict.query
                }
            }

            override fun close(): Unit = Unit
        }

    fun browse(url: String) {
        val query = url.substringAfter('?')
        assertEquals("S256", queryParam(query, "code_challenge_method"))
        val callback = queryParam(query, "redirect_uri").orEmpty().removePrefix("http://127.0.0.1:1")
        requests.trySend("GET $callback?code=abc&state=${queryParam(query, "state")} HTTP/1.1\r\n\r\n")
    }
}

/** A launcher that cannot start anything, as for a program that does not exist. */
internal val NO_PROGRAMS =
    Launcher {
        command,
        _,
        _,
        ->
        throw McpException(ClientError.Spawn(command, "No such file or directory"))
    }

internal fun platform(
    http: HttpTransport = RoutedHttp { Answer(404) },
    redirects: Redirects = FakeRedirects(),
    launcher: Launcher = NO_PROGRAMS,
    clock: () -> Long = { NOW },
): McpPlatform = McpPlatform(launcher, http, redirects, environment = emptyMap(), clock = clock)

internal const val NOW = 1_000_000L

/**
 * A test on the real clock: the client's timeouts and the person's delays race each other, which virtual time would
 * settle instantly in either direction.
 */
internal fun real(block: suspend CoroutineScope.() -> Unit): TestResult =
    runTest { withContext(Dispatchers.Default) { block() } }
