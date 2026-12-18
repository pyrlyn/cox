package cox.pluginhost

import cox.protocol.ProviderError
import cox.provider.testkit.FakeReply
import cox.provider.testkit.FakeTransport
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The archive's `cox_http` tests, over a scripted transport instead of a mock server. */
class HttpFunctionTest {
    private fun env(
        transport: FakeTransport?,
        vararg granted: String,
    ) = HostEnv("t", granted = granted.toSet(), services = HostServices(http = transport))

    private fun get(url: String) = """{"method":"GET","url":"$url"}"""

    @Test
    fun aRequestToAnAllowedHostRoundTrips() {
        val transport = FakeTransport(FakeReply(201, mapOf("x-a" to "1"), listOf("hi".encodeToByteArray())))
        val request = """{"method":"POST","url":"$URL/ok#top","headers":{"x-q":"v"},"body":"sent"}"""

        val reply = env(transport, NET).reply("cox_http", "cox_command", request)

        assertEquals("""{"Ok":{"body":"hi","headers":{"x-a":"1"},"status":201}}""", reply)
        val sent = transport.calls.single()
        assertEquals("$URL/ok", sent.url)
        assertEquals("sent", sent.body)
        assertEquals(listOf("x-q" to "v"), sent.headers.map { it.name to it.value })
    }

    @Test
    fun aHostOutsideTheAllowListIsRefusedBeforeAnythingIsSent() {
        val transport = FakeTransport()

        assertEquals(
            Replies.notGranted("net:127.0.0.1"),
            env(transport, "net:api.github.com").reply("cox_http", "cox_command", get("$URL/x")),
        )
        assertEquals(Replies.notGranted("net"), env(transport).reply("cox_http", "cox_command", get("$URL/x")))
        assertEquals(Replies.NOT_IN_THIS_CONTEXT, env(transport, NET).reply("cox_http", "cox_render", get("$URL/x")))
        assertTrue(transport.calls.isEmpty(), "a refused request was sent")
    }

    @Test
    fun theProviderHostIsOpenOnlyToItsStreamWithTheKeyTheHostAdds() {
        val transport = FakeTransport(FakeReply.body("streamed"))
        val env = env(transport)
        assertTrue(env.bindProvider("own", URL, "Authorization" to "Bearer k", timeout = null))
        val request = """{"method":"POST","url":"$URL/v1","headers":{"authorization":"guest"},"body":"{}"}"""

        val replies =
            runBlocking {
                env.withProvider("own") {
                    listOf("cox_on_event", "cox_command", "cox_hook", "cox_tool_call", "cox_provider_stream")
                        .map { env.reply("cox_http", it, request) }
                }
            }

        assertEquals(List(4) { Replies.NOT_IN_THIS_CONTEXT }, replies.dropLast(1))
        assertEquals("""{"Ok":{"body":"streamed","headers":{},"status":200}}""", replies.last())
        val sent =
            transport.calls
                .single()
                .headers
                .single()
        assertEquals("authorization" to "Bearer k", sent.name to sent.value)
        assertTrue(sent.sensitive)
        // Once the stream is over, the section is closed again.
        assertEquals(Replies.NOT_IN_THIS_CONTEXT, env.reply("cox_http", "cox_provider_stream", request))
    }

    @Test
    fun aBodyOverTheCapIsTooLargeWhetherDeclaredOrStreamed() {
        val over = PluginNet.MAX_HTTP_RESPONSE_BYTES + 1
        val transport =
            FakeTransport(
                FakeReply.body("a".repeat(over), chunkBytes = CHUNK),
                FakeReply(headers = mapOf("content-length" to "$over")),
            )
        val env = env(transport, NET)

        repeat(2) {
            assertEquals(
                Replies.tooLarge(PluginNet.MAX_HTTP_RESPONSE_BYTES),
                env.reply("cox_http", "cox_command", get("$URL/big")),
            )
        }
    }

    @Test
    fun aRedirectIsAnsweredNotFollowed() {
        val transport = FakeTransport(FakeReply(302, mapOf("location" to "$URL/elsewhere")))

        val reply = env(transport, NET).reply("cox_http", "cox_command", get("$URL/r"))

        assertEquals("""{"Ok":{"body":"","headers":{"location":"$URL/elsewhere"},"status":302}}""", reply)
        assertEquals(1, transport.calls.size)
    }

    @Test
    fun whatTheSessionClientCannotSendIsRefusedNotChanged() {
        val env = env(FakeTransport(), NET)

        fun send(request: String) = env.reply("cox_http", "cox_command", request)

        assertEquals(
            Replies.failed("http method `PUT` is not available in this cox"),
            send("""{"method":"PUT","url":"$URL/x"}"""),
        )
        assertEquals(
            Replies.failed("a GET with a body is not available in this cox"),
            send("""{"method":"GET","url":"$URL/x","body":"b"}"""),
        )
        assertEquals(
            Replies.failed("the Host header comes from the url"),
            send("""{"method":"GET","url":"$URL/x","headers":{"Host":"evil.test"}}"""),
        )
        assertEquals(
            Replies.failed("bad header name \\\"a b\\\""),
            send("""{"method":"GET","url":"$URL/x","headers":{"a b":"1"}}"""),
        )
        assertEquals(
            Replies.failed("only http and https urls"),
            send("""{"method":"GET","url":"file:///etc/passwd"}"""),
        )
    }

    @Test
    fun aTransportFailureKeepsItsKind() {
        val transport = FakeTransport(FakeReply.broken(ProviderError.Timeout), FakeReply.broken(ProviderError.Network))
        val env = env(transport, NET)

        assertEquals("""{"Err":{"kind":"timeout"}}""", env.reply("cox_http", "cox_command", get("$URL/x")))
        assertTrue(env.reply("cox_http", "cox_command", get("$URL/x")).startsWith("""{"Err":{"kind":"transient","""))
        assertEquals(
            Replies.failed("http is not available in this cox"),
            env(null, NET).reply("cox_http", "cox_command", get("$URL/x")),
        )
    }

    private companion object {
        const val URL = "http://127.0.0.1:8080"
        const val NET = "net:127.0.0.1"
        const val CHUNK = 64 * 1024
    }

    @Test
    fun bracketedIpv6AuthorityRequiresColonBeforePort() {
        assertFailsWith<Refused> { WebTarget.parse("http://[::1]8080/x") }
        assertFailsWith<Refused> { WebTarget.parse("http://[::1]foo/x") }
    }
}
