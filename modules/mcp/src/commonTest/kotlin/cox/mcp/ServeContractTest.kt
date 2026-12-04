package cox.mcp

import cox.jsonrpc.ChannelTransport
import cox.jsonrpc.Peer
import cox.jsonrpc.RpcException
import cox.jsonrpc.flag
import cox.jsonrpc.text
import cox.protocol.Concurrency
import cox.protocol.Risk
import cox.protocol.SessionId
import cox.protocol.Tool
import cox.protocol.ToolCx
import cox.protocol.ToolError
import cox.protocol.ToolException
import cox.protocol.ToolOutput
import cox.protocol.ToolSpec
import cox.protocol.stringOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private val SCHEMA = json("""{"type":"object","properties":{"text":{"type":"string"}},"required":["text"]}""")

private fun spec(name: String): ToolSpec =
    ToolSpec(name, "$name tool", SCHEMA, deferred = false, risk = Risk.READ_ONLY, concurrency = Concurrency.PARALLEL)

/** Echoes `text`; a missing or non-string `text` is an invalid-arguments result. */
private class EchoText : Tool {
    override val spec: ToolSpec = spec("echo")

    override fun subject(input: JsonElement): String = "echo"

    override suspend fun call(
        input: JsonElement,
        cx: ToolCx,
    ): ToolOutput {
        val text = ((input as? JsonObject)?.get("text") as? JsonPrimitive)?.takeIf { it.isString }?.content
        return if (text == null) {
            ToolOutput("invalid arguments: `text` is required", isError = true)
        } else {
            ToolOutput("echo: $text", isError = false)
        }
    }
}

/** Fails with a typed [ToolError]. */
private class Missing : Tool {
    override val spec: ToolSpec = spec("missing")

    override fun subject(input: JsonElement): String = "missing"

    override suspend fun call(
        input: JsonElement,
        cx: ToolCx,
    ): ToolOutput = throw ToolException(ToolError.NotFound)
}

/** Sleeps, then echoes; counts how many calls overlap. */
private class Slow : Tool {
    private val lock = Mutex()
    private var running = 0
    var peak = 0
        private set

    override val spec: ToolSpec = spec("slow")

    override fun subject(input: JsonElement): String = "slow"

    override suspend fun call(
        input: JsonElement,
        cx: ToolCx,
    ): ToolOutput {
        lock.withLock { peak = maxOf(peak, ++running) }
        delay(SLOW_CALL)
        lock.withLock { running-- }
        return ToolOutput("slow: ${input.stringOrNull("text").orEmpty()}", isError = false)
    }
}

private val SLOW_CALL = 50.milliseconds
private const val CONCURRENT_CALLS = 8
private const val NOT_A_STRING = 42

private fun textOf(result: JsonElement): String =
    ((result as JsonObject)["content"] as JsonArray).joinToString("") { (it as JsonObject).text("text").orEmpty() }

private fun isError(result: JsonElement): Boolean? = (result as JsonObject).flag("isError")

private fun call(
    name: String,
    arguments: JsonObject?,
): JsonObject =
    buildJsonObject {
        put("name", JsonPrimitive(name))
        arguments?.let { put("arguments", it) }
    }

/**
 * Ported from the archive's `serve_contract.rs` (#98, archive PR #490): what `tools/list` and `tools/call` answer
 * for success, a tool's own error, a [ToolException], bad arguments and an unknown tool, and that calls on one
 * connection run side by side.
 */
class ServeContractTest {
    private class Harness(
        val client: Peer,
        val slow: Slow,
    )

    private fun served(test: suspend Harness.() -> Unit) =
        real {
            val slow = Slow()
            val (clientEnd, serverEnd) = ChannelTransport.pair()
            val server =
                ToolServer(
                    listOf(EchoText(), Missing(), slow),
                    { null },
                    CxTemplate(WORKSPACE, NoArchive, SessionId.new()),
                )
            val serving = launch { server.serve(serverEnd) }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val client = mcpPeer(clientEnd, scope) { method, _ -> unknown(method) }.also { it.start() }
            client.request(
                "initialize",
                json("""{"protocolVersion":"$PROTOCOL_VERSION","capabilities":{},"clientInfo":{"name":"c"}}"""),
            )
            client.notify("notifications/initialized")
            Harness(client, slow).test()
            client.close()
            // The server exits when the client hangs up.
            withTimeout(5.seconds) { serving.join() }
            scope.cancel()
        }

    @Test
    fun toolsListCarriesNamesDescriptionsAndSchemas() =
        served {
            val listed = client.request("tools/list", null) as JsonObject
            val tools = (listed["tools"] as JsonArray).map { it as JsonObject }
            assertEquals(listOf("echo", "missing", "slow"), tools.mapNotNull { it.text("name") }.sorted())
            for (tool in tools) {
                assertEquals("${tool.text("name")} tool", tool.text("description"))
                assertEquals(SCHEMA, tool["inputSchema"])
            }
        }

    @Test
    fun toolsCallSuccessHasOneTextBlockAndNoErrorFlag() =
        served {
            val ok = client.request("tools/call", call("echo", json("""{"text":"hi"}""")))
            assertEquals(false, isError(ok))
            assertEquals(1, ((ok as JsonObject)["content"] as JsonArray).size)
            assertEquals("echo: hi", textOf(ok))
        }

    @Test
    fun unknownToolIsAProtocolErrorNamingTheTool() =
        served {
            val error = assertFailsWith<RpcException> { client.request("tools/call", call("nope", null)) }
            assertTrue("unknown tool `nope`" in error.error.message, error.error.message)
            // The connection survives the error.
            assertEquals(
                "echo: still up",
                textOf(client.request("tools/call", call("echo", json("""{"text":"still up"}""")))),
            )
        }

    @Test
    fun invalidArgumentsBecomeAnErrorResult() =
        served {
            for (arguments in listOf(null, json("""{"text":$NOT_A_STRING}"""), json("""{"other":"x"}"""))) {
                val result = client.request("tools/call", call("echo", arguments))
                assertEquals(true, isError(result), "$arguments")
                assertTrue(textOf(result).startsWith("invalid arguments"), "$result")
            }
        }

    @Test
    fun toolErrorMapsToAnErrorResultWithItsMessage() =
        served {
            val result = client.request("tools/call", call("missing", json("""{"text":"x"}""")))
            assertEquals(true, isError(result))
            assertEquals(ToolError.NotFound.describe(), textOf(result))
        }

    @Test
    fun concurrentCallsEachGetTheirOwnAnswer() =
        served {
            val answers =
                coroutineScope {
                    (0 until CONCURRENT_CALLS)
                        .map { i ->
                            async { i to client.request("tools/call", call("slow", json("""{"text":"n$i"}"""))) }
                        }.awaitAll()
                }
            for ((i, result) in answers) {
                assertEquals(false, isError(result))
                assertEquals("slow: n$i", textOf(result))
            }
            assertEquals((0 until CONCURRENT_CALLS).toList(), answers.map { it.first }.sorted())
            assertTrue(slow.peak > 1, "calls on one connection should overlap")
        }
}
