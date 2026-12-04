package cox.mcp

import cox.jsonrpc.ChannelTransport
import cox.jsonrpc.RpcError
import cox.jsonrpc.RpcException
import cox.jsonrpc.obj
import cox.protocol.McpServerConfig
import cox.protocol.Risk
import cox.protocol.SessionId
import cox.protocol.ToolException
import cox.protocol.ToolOutput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** A two-field form; `name` comes before `age` on the wire, and so in the questions. */
private val FORM =
    json(
        """{"mode":"form","message":"Sign up","requestedSchema":{"type":"object",
        "properties":{"name":{"type":"string"},"age":{"type":"integer","minimum":0}},"required":["name"]}}""",
    )

/** A URL elicitation as a server sends it. */
private fun url(target: String): JsonObject =
    json("""{"mode":"url","message":"Link your account","url":${JsonPrimitive(target)},"elicitationId":"e1"}""")

internal fun unknown(method: String): Nothing = throw RpcException(RpcError(RpcError.METHOD_NOT_FOUND, method))

/** What a server that elicited saw: the client's answer and the capabilities it declared. */
private class Elicited(
    val answer: JsonObject,
    val capabilities: JsonObject?,
)

/** Ported from the archive's `tests/client.rs`; the discovery test there is in [DiscoveryTest]. */
class ClientTest {
    /** A [ToolServer] on one end of an in-memory pair; returns the client end and the server's job to kill. */
    private suspend fun CoroutineScope.serve(): Pair<McpClient, Job> {
        val (client, server) = ChannelTransport.pair()
        val tools = ToolServer(listOf(Echo()), Gate { null }, CxTemplate(WORKSPACE, NoArchive, SessionId.new()))
        val job = launch { tools.serve(server) }
        return McpClient.fromTransport("t", client, 2.seconds) to job
    }

    @Test
    fun clientRoundTripsANamespacedCallOverADuplex() =
        real {
            val (client, job) = serve()
            val tools = client.tools(true)
            assertEquals(1, tools.size)
            val spec = tools[0].spec
            assertEquals("mcp__t__echo", spec.name)
            assertTrue(spec.deferred)
            // No annotations from the server: the default risk is `Write`.
            assertEquals(Risk.WRITE, spec.risk)
            assertEquals(JsonPrimitive("object"), (spec.inputSchema as JsonObject)["type"])
            assertEquals("mcp__t__echo", tools[0].subject(EMPTY))
            val out = tools[0].call(json("""{"text":"hi"}"""), cx())
            assertFalse(out.isError)
            assertEquals("echo: hi", out.text)
            client.close()
            job.cancelAndJoin()
        }

    @Test
    fun clientServerCrashDoesNotEndSession() =
        real {
            val (client, job) = serve()
            val tools = client.tools(true)
            job.cancelAndJoin()
            // The dead server is an error the model reads, not a crash or a hang.
            val out: ToolOutput? =
                withTimeout(5.seconds) {
                    try {
                        tools[0].call(json("""{"text":"hi"}"""), cx())
                    } catch (_: ToolException) {
                        null
                    }
                }
            if (out != null) assertTrue(out.isError, out.text)
            client.close()
            // A server that never starts is a notice, not an error; the real missing program is in `posixTest`.
            val servers = mapOf("ghost" to McpServerConfig(command = "/definitely/not/a/server"))
            val got = connectAll(servers, ConnectOptions(2.seconds, deferred = true), Auth(), platform())
            assertTrue(got.clients.isEmpty() && got.tools.isEmpty())
            assertEquals(1, got.notices.size)
            assertTrue(got.notices[0].startsWith("mcp server `ghost` skipped:"), got.notices.toString())
        }

    /** Calls the one tool, `ask`, of a server that sends [params] as an `elicitation/create` and returns the answer. */
    private suspend fun elicit(
        params: JsonObject,
        ask: Asker?,
        timeout: Duration,
    ): Elicited {
        val (client, server) = ChannelTransport.pair()
        val eliciting =
            TestServer(server) { method, _ ->
                when (method) {
                    "tools/list" -> toolsList("""{"name":"ask","description":"asks the person","inputSchema":{}}""")
                    "tools/call" -> textResult(peer.request("elicitation/create", params).toString())
                    else -> unknown(method)
                }
            }
        val mcp = McpClient.fromTransport("e", client, timeout, Auth(ask = ask))
        try {
            val out = mcp.tools(false)[0].call(EMPTY, cx())
            assertFalse(out.isError, out.text)
            return Elicited(json(out.text), eliciting.clientCapabilities)
        } finally {
            mcp.close()
            eliciting.kill()
        }
    }

    @Test
    fun formElicitationRoundTripsThroughTheAsker() =
        real {
            val person = Person(listOf("Ada", "36", "send"))
            val got = elicit(FORM, person, 5.seconds)
            assertEquals(json("""{"action":"accept","content":{"name":"Ada","age":36}}"""), got.answer)
            val elicitation = assertNotNull(got.capabilities?.obj("elicitation"))
            assertNotNull(elicitation["form"])
            assertNotNull(elicitation["url"])
            assertEquals(3, person.seen.size)
            assertTrue(person.seen[0].startsWith("Sign up — name"), person.seen.toString())
            // The review names the fields, never the answers (A78).
            assertEquals("Sign up — send name, age?", person.seen[2])
        }

    @Test
    fun reviewDeclineAnswersDecline() =
        real {
            val got = elicit(FORM, Person(listOf("Ada", "", "decline")), 5.seconds)
            assertEquals(json("""{"action":"decline"}"""), got.answer)
        }

    @Test
    fun dismissedQuestionAnswersCancel() =
        real {
            val got = elicit(FORM, Person(listOf(null)), 5.seconds)
            assertEquals(json("""{"action":"cancel"}"""), got.answer)
        }

    @Test
    fun noAskerDeclaresNoElicitationCapability() =
        real {
            val got = elicit(FORM, null, 5.seconds)
            assertNull(assertNotNull(got.capabilities)["elicitation"])
            assertEquals(json("""{"action":"decline"}"""), got.answer)
        }

    /** A78: the call's 200 ms deadline stops while the person takes 500 ms per question. */
    @Test
    fun waitingForAPersonDoesNotTimeOutTheCall() =
        real {
            val person = Person(listOf("Ada", "7", "send"), delay = 500.milliseconds)
            val got = elicit(FORM, person, 200.milliseconds)
            assertEquals(json("""{"action":"accept","content":{"name":"Ada","age":7}}"""), got.answer)
        }

    @Test
    fun urlElicitationShowsTheUrlAndDeclinesOnDecline() =
        real {
            // Only `decline` is answered here; what `open` does is in ElicitTest, with a recording opener.
            val person = Person(listOf("decline"))
            val got = elicit(url("https://example.com/cb"), person, 5.seconds)
            assertEquals(json("""{"action":"decline"}"""), got.answer)
            assertEquals(listOf("Link your account · open https://example.com/cb · host: example.com"), person.seen)
        }

    @Test
    fun fileSchemeElicitationIsDeclinedUnasked() =
        real {
            val person = Person(emptyList())
            val got = elicit(url("file:///etc/passwd"), person, 5.seconds)
            assertEquals(json("""{"action":"decline"}"""), got.answer)
            assertTrue(person.seen.isEmpty())
        }
}
