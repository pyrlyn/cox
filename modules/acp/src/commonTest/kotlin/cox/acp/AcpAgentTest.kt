package cox.acp

import cox.core.Permission
import cox.jsonrpc.ClosedException
import cox.jsonrpc.LineTransport
import cox.jsonrpc.Peer
import cox.jsonrpc.RequestHandler
import cox.jsonrpc.RpcError
import cox.jsonrpc.RpcException
import cox.jsonrpc.obj
import cox.jsonrpc.text
import cox.pluginapi.AgentMode
import cox.pluginapi.ExternalAgentDecl
import cox.pluginhost.ExternalAgentCommand
import cox.pluginhost.ProgramEntry
import cox.pluginhost.ProgramFiles
import cox.protocol.ApprovalPolicy
import cox.protocol.CoreError
import cox.protocol.CoreException
import cox.protocol.Event
import cox.protocol.ItemKind
import cox.protocol.PermissionMode
import cox.protocol.PermissionsConfig
import cox.protocol.SandboxMode
import cox.protocol.TurnId
import cox.session.AcpHost
import cox.session.AgentLaunch
import cox.session.AgentProcess
import cox.session.AgentSpawner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** One end of a byte pipe joined back to back with another, as a child's stdio is to its parent. */
private class ChannelPipe(
    private val inbox: Channel<ByteArray>,
    private val outbox: Channel<ByteArray>,
) : AgentProcess {
    private var left = ByteArray(0)
    var closed = false

    override suspend fun read(buffer: ByteArray): Int {
        if (left.isEmpty()) left = inbox.receiveCatching().getOrNull() ?: return -1
        val count = minOf(buffer.size, left.size)
        left.copyInto(buffer, 0, 0, count)
        left = left.copyOfRange(count, left.size)
        return count
    }

    override suspend fun write(bytes: ByteArray) {
        try {
            outbox.send(bytes)
        } catch (gone: ClosedSendChannelException) {
            throw ClosedException(cause = gone)
        }
    }

    override suspend fun close() {
        closed = true
        inbox.close()
        outbox.close()
    }

    override fun stderrTail(): String = "agent log tail\n"
}

/**
 * A scripted ACP agent: it answers the handshake, streams [chunks] as its answer and, when [asks] names a command,
 * asks the client's permission to run it before it ends the turn, or fails the prompt with [refuse].
 */
private class FakeAcpAgent(
    private val chunks: List<String>,
    private val asks: String? = null,
    private val refuse: RpcError? = null,
) {
    val seen = ArrayList<Pair<String, JsonObject?>>()
    val outcomes = ArrayList<JsonElement>()
    val pipes = ArrayList<ChannelPipe>()

    fun spawner(scope: CoroutineScope): AgentSpawner =
        AgentSpawner { _, _, _ ->
            val toAgent = Channel<ByteArray>(Channel.UNLIMITED)
            val toClient = Channel<ByteArray>(Channel.UNLIMITED)
            val own = ChannelPipe(toAgent, toClient)
            lateinit var peer: Peer
            peer = Peer(LineTransport(own), scope, handler { peer })
            peer.start()
            ChannelPipe(toClient, toAgent).also { pipes += it }
        }

    private fun handler(peer: () -> Peer) =
        object : RequestHandler {
            override suspend fun handle(
                method: String,
                params: JsonObject?,
            ): JsonElement {
                seen += method to params
                return when (method) {
                    Methods.INITIALIZE -> buildJsonObject { put("protocolVersion", PROTOCOL_VERSION) }
                    Methods.SESSION_NEW -> buildJsonObject { put("sessionId", "s1") }
                    Methods.SESSION_PROMPT -> prompt(peer())
                    else -> throw RpcException(RpcError(RpcError.METHOD_NOT_FOUND, method))
                }
            }

            override suspend fun notified(
                method: String,
                params: JsonObject?,
            ) = Unit
        }

    private suspend fun prompt(peer: Peer): JsonElement {
        refuse?.let { throw RpcException(it) }
        for (chunk in chunks) {
            peer.notify(
                Methods.SESSION_UPDATE,
                buildJsonObject {
                    put("sessionId", "s1")
                    putJsonObject("update") {
                        put(Updates.KIND, Updates.AGENT_MESSAGE)
                        putJsonObject("content") {
                            put("type", "text")
                            put("text", chunk)
                        }
                    }
                },
            )
        }
        if (asks != null) outcomes += peer.request(Methods.REQUEST_PERMISSION, permissionRequest(asks))
        return buildJsonObject { put("stopReason", "end_turn") }
    }

    private fun permissionRequest(command: String) =
        buildJsonObject {
            put("sessionId", "s1")
            putJsonObject("toolCall") {
                put("toolCallId", "t1")
                put("title", "Run $command")
                put("kind", "execute")
                putJsonObject("rawInput") { put("command", command) }
            }
            putJsonArray("options") {
                for (kind in listOf("allow_once", "allow_always", "reject_once")) {
                    add(
                        buildJsonObject {
                            put("optionId", "opt-$kind")
                            put("name", kind)
                            put("kind", kind)
                        },
                    )
                }
            }
        }
}

// The agent is a bare program on PATH, and the test never looks at the disk.
private object OnPath : ProgramFiles {
    override fun entry(path: String): ProgramEntry? = null

    override fun isExecutable(path: String): Boolean = true
}

class AcpAgentTest {
    private fun TestScope.driver(agent: FakeAcpAgent): AcpAgent {
        val decl = ExternalAgentDecl("cursor", "agent", listOf("acp"), AgentMode.Acp, keyEnv = "CURSOR_API_KEY")
        val command = ExternalAgentCommand.resolve("cursor", "/pkg", decl, OnPath) { p, a -> listOf(p) + a }
        val launch = AgentLaunch(command, "test-key", "/work", mapOf("PATH" to "/bin"), agent.spawner(backgroundScope))
        val rules = PermissionsConfig(allow = listOf("Bash(git:*)"))
        val host =
            AcpHost(
                Permission.compile(rules, "/home/me", "/work"),
                PermissionMode.DEFAULT,
                ApprovalPolicy.ON_REQUEST,
                SandboxMode.WORKSPACE_WRITE,
                "/work",
            ) { null }
        return AcpAgent(launch, host)
    }

    @Test
    fun theAgentsMessageChunksAreTheTurnsAnswer() =
        runTest {
            val agent = FakeAcpAgent(listOf("hel", "lo"))
            val events = ArrayList<Event>()

            val usage = driver(agent).turn(TurnId.new(), "say hello") { events += it }

            assertEquals(null, usage)
            assertEquals(
                listOf(Methods.INITIALIZE, Methods.SESSION_NEW, Methods.SESSION_PROMPT),
                agent.seen.map { it.first },
            )
            val init = agent.seen[0].second
            val capabilities = init?.obj("clientCapabilities")
            assertEquals(JsonPrimitive(false), capabilities?.obj("fs")?.get("readTextFile"), "no file system offered")
            assertEquals(JsonPrimitive(false), capabilities?.get("terminal"), "no terminal offered")
            assertEquals("/work", agent.seen[1].second?.text("cwd"))
            val started = events.filterIsInstance<Event.ItemStarted>().single()
            assertEquals(ItemKind.AssistantMessage("hello"), started.kind)
            assertEquals(Event.ItemDone(started.item), events.last())
            assertTrue(agent.pipes.single().closed, "the agent outlived its turn")
        }

    @Test
    fun aPermissionTheEngineAllowsIsGrantedOnce() =
        runTest {
            val agent = FakeAcpAgent(listOf("ok"), asks = "git status")

            driver(agent).turn(TurnId.new(), "status") {}

            assertEquals("opt-allow_once", agent.outcomes.single().outcomeId())
        }

    @Test
    fun aPermissionTheEngineWouldAskAboutIsRefused() =
        runTest {
            val agent = FakeAcpAgent(listOf("ok"), asks = "curl https://example.invalid")

            driver(agent).turn(TurnId.new(), "fetch") {}

            assertEquals("opt-reject_once", agent.outcomes.single().outcomeId())
        }

    @Test
    fun aFailedPromptIsTheAgentsErrorWithItsStderr() =
        runTest {
            val agent = FakeAcpAgent(emptyList(), refuse = RpcError(RpcError.INTERNAL_ERROR, "rate limited"))

            val failed = assertFailsWith<CoreException> { driver(agent).turn(TurnId.new(), "work") {} }

            assertEquals(CoreError.ExternalAgent("cursor", "rate limited: agent log tail"), failed.error)
            assertTrue(agent.pipes.single().closed)
        }
}

private fun JsonElement.outcomeId(): String? = (this as? JsonObject)?.obj("outcome")?.text("optionId")
