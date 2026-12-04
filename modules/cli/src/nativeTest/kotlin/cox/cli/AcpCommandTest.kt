package cox.cli

import cox.config.loadConfigFiles
import cox.jsonrpc.ChannelTransport
import cox.jsonrpc.Peer
import cox.jsonrpc.RequestHandler
import cox.jsonrpc.RpcError
import cox.jsonrpc.RpcException
import cox.store.testkit.withHome
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.io.files.Path
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

private const val HELLO = """
[[turn]]
text = "hello from acp"
"""

/** The client's side: the agent's text, and no answer to anything it is asked. */
private class TextClient : RequestHandler {
    val text = StringBuilder()

    override suspend fun handle(
        method: String,
        params: JsonObject?,
    ): JsonElement = throw RpcException(RpcError(RpcError.METHOD_NOT_FOUND, method))

    override suspend fun notified(
        method: String,
        params: JsonObject?,
    ) {
        val content = params?.get("update")?.jsonObject?.get("content") as? JsonObject ?: return
        (content["text"] as? JsonPrimitive)?.let { text.append(it.content) }
    }
}

/** `cox acp` in a scratch home with the scripted double: [client] talks to it over an in-process pair. */
private suspend fun Scratch.serving(
    client: TextClient,
    talk: suspend (Peer) -> Unit,
) = coroutineScope {
    write(Path(cwd, "scenario.toml"), HELLO)
    val environment =
        mapOf(
            "COX_HOME" to home.toString(),
            "HOME" to home.toString(),
            "COX_PROVIDER" to "scripted",
            "COX_SCENARIO" to "scenario.toml",
        )
    val host = Host(RecordingConsole(), environment, cwd)
    val (serverEnd, clientEnd) = ChannelTransport.pair()
    val load = { at: Path -> loadConfigFiles(at, home, environment, JsonObject(emptyMap())) }
    launch { serveAcp(RunPlace(cwd, home, host), load, serverEnd) }
    val peer = Peer(clientEnd, this, client)
    peer.start()
    peer.request("initialize", buildJsonObject { put("protocolVersion", 1) })
    try {
        talk(peer)
    } finally {
        peer.close()
    }
}

private suspend fun Peer.newSession(cwd: String): JsonElement =
    request(
        "session/new",
        buildJsonObject {
            put("cwd", cwd)
            putJsonArray("mcpServers") {}
        },
    )

class AcpCommandTest {
    @Test
    fun aScriptedPromptRunsThroughCoxAcp() =
        withHome { root ->
            val scratch = Scratch(root)
            val client = TextClient()
            var stop = ""
            scratch.serving(client) { peer ->
                val session = peer.newSession(scratch.cwd.toString()).jsonObject.getValue("sessionId")
                val answer =
                    peer.request(
                        "session/prompt",
                        buildJsonObject {
                            put("sessionId", session)
                            putJsonArray("prompt") {
                                add(
                                    buildJsonObject {
                                        put("type", "text")
                                        put("text", "hi")
                                    },
                                )
                            }
                        },
                    )
                stop =
                    answer.jsonObject
                        .getValue("stopReason")
                        .jsonPrimitive.content
            }
            assertEquals("hello from acp", client.text.toString())
            assertEquals("end_turn", stop)
        }

    @Test
    fun aSessionInAFolderThatIsNotThereIsAnErrorAnswer() =
        withHome { root ->
            val scratch = Scratch(root)
            scratch.serving(TextClient()) { peer ->
                assertFailsWith<RpcException> { peer.newSession(Path(root, "missing").toString()) }
            }
        }

    @Test
    fun acpIsACommand() =
        withHome { root ->
            val ran = Scratch(root).cox("acp", "--help")
            assertEquals(EXIT_OK, ran.exit, ran.err.toString())
            val help = ran.out.joinToString("\n")
            assertTrue(help.startsWith("Agent Client Protocol server on stdio\n\nUsage: cox acp"), help)
        }
}
