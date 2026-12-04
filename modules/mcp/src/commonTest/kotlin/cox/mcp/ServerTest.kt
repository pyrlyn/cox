package cox.mcp

import cox.jsonrpc.ChannelTransport
import cox.jsonrpc.RpcError
import cox.jsonrpc.RpcException
import cox.jsonrpc.flag
import cox.jsonrpc.text
import cox.protocol.Risk
import cox.protocol.SessionId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** Lets read-only calls through and denies the rest, as `cox mcp serve`'s `never` policy does. */
private val READ_ONLY_GATE =
    Gate { call ->
        if (call.risk ==
            Risk.READ_ONLY
        ) {
            null
        } else {
            "${call.risk} calls are not allowed here"
        }
    }

private fun textOf(result: JsonElement): String =
    ((result as JsonObject)["content"] as JsonArray).joinToString("") { (it as JsonObject).text("text").orEmpty() }

private fun isError(result: JsonElement): Boolean? = (result as JsonObject).flag("isError")

/** Ported from the archive's `tests/server.rs`; the client side is a bare JSON-RPC peer, as rmcp's `()` client was. */
class ServerTest {
    @Test
    fun serverListsToolsAndRunsAGatedCallOverADuplex() =
        real {
            val (clientEnd, serverEnd) = ChannelTransport.pair()
            val server =
                ToolServer(
                    listOf(Echo(), Echo(Risk.WRITE)),
                    READ_ONLY_GATE,
                    CxTemplate(WORKSPACE, NoArchive, SessionId.new()),
                )
            val serving = launch { server.serve(serverEnd) }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val client = mcpPeer(clientEnd, scope) { method, _ -> unknown(method) }.also { it.start() }

            val hello =
                client.request(
                    "initialize",
                    json(
                        """{"protocolVersion":"$PROTOCOL_VERSION","capabilities":{},
                        "clientInfo":{"name":"c","version":"0"}}""",
                    ),
                ) as JsonObject
            assertEquals(PROTOCOL_VERSION, hello.text("protocolVersion"))
            assertEquals(json("""{"tools":{}}"""), hello["capabilities"])
            client.notify("notifications/initialized")

            val listed = (client.request("tools/list", null) as JsonObject)["tools"] as JsonArray
            assertEquals(
                listOf("echo", "touch"),
                listed.map { (it as JsonObject)["name"]!!.jsonPrimitive.content }.sorted(),
            )

            val ok = client.request("tools/call", json("""{"name":"echo","arguments":{"text":"hi"}}"""))
            assertEquals(false, isError(ok))
            assertEquals("echo: hi", textOf(ok))

            // A denied call is a result the model reads, not a protocol error.
            val denied = client.request("tools/call", json("""{"name":"touch"}"""))
            assertEquals(true, isError(denied))
            assertTrue(textOf(denied).startsWith("denied: WRITE"), denied.toString())

            val unknown = assertFailsWith<RpcException> { client.request("tools/call", json("""{"name":"nope"}""")) }
            assertEquals(RpcError.INVALID_PARAMS, unknown.error.code)
            assertEquals("unknown tool `nope`", unknown.error.message)

            client.close()
            // The server exits when the client hangs up.
            withTimeout(5.seconds) { serving.join() }
            scope.cancel()
        }
}
