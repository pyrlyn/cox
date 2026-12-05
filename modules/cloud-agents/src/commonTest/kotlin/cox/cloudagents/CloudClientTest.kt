package cox.cloudagents

import cox.protocol.ProviderError
import cox.protocol.ProviderException
import cox.provider.RetryPolicy
import cox.provider.testkit.FakeReply
import cox.provider.testkit.FakeTransport
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class CloudClientTest {
    private fun client(vararg replies: FakeReply): Pair<CloudClient, FakeTransport> {
        val wire = FakeTransport(*replies)
        return CloudClient(wire, KEY, RetryPolicy(maxRetries = 2, base = 1.milliseconds)) { HALF } to wire
    }

    private fun sse(body: String) = FakeReply.body(body)

    private fun json(body: String) = FakeReply.body(body)

    @Test
    fun theKeyGoesOutAsABearerHeaderOnlyWithCoxsUserAgent() =
        runTest {
            val (client, wire) = client(json(RUNNING))

            val run = client.getRun("bc-1", "run-1")

            assertEquals(RunStatus.RUNNING, run.status)
            val call = wire.calls.single()
            assertEquals("https://api.cursor.com/v1/agents/bc-1/runs/run-1", call.url)
            assertEquals("GET", call.method)
            val headers = call.headers.associate { it.name to it.value }
            assertEquals("Bearer $KEY", headers["authorization"])
            assertTrue(call.headers.single { it.name == "authorization" }.sensitive)
            assertEquals(CloudClient.AGENT, headers["user-agent"])
            assertTrue(CloudClient.AGENT.matches(Regex("cox/[0-9A-Za-z.+-]+")), CloudClient.AGENT)
            assertFalse("x-api-key" in headers)
            assertFalse(KEY in call.url)
        }

    @Test
    fun aCreateOrCancelIsSentOnceButAGetIsRetried() =
        runTest {
            val unavailable = Array(6) { FakeReply.error(503) }
            val (client, wire) = client(*unavailable)
            val request = CreateAgentRequest.of("fix it", Repo("https://github.com/a/b"))

            assertFailsWith<CloudException> { client.createAgent(request) }
            assertFailsWith<CloudException> { client.createRun("bc-1", CreateRunRequest(Prompt("more"))) }
            assertFailsWith<CloudException> { client.cancelRun("bc-1", "run-1") }
            assertEquals(3, wire.calls.size, "one attempt per POST")
            assertEquals(listOf("POST", "POST", "POST"), wire.calls.map { it.method })

            val failed = assertFailsWith<CloudException> { client.getRun("bc-1", "run-1") }

            assertEquals(CloudError.Http(ProviderError.Overloaded), failed.error)
            assertEquals(3, wire.calls.size - 3, "a GET gets the first try plus max_retries")
        }

    @Test
    fun anErrorNeverCarriesTheKey() =
        runTest {
            val echo = """{"error":{"message":"bad header Bearer $KEY"}}"""
            val (client, _) = client(FakeReply.error(400, echo))

            val failed =
                assertFailsWith<CloudException> {
                    client.createAgent(CreateAgentRequest.of("x", Repo("https://github.com/a/b")))
                }

            assertFalse(KEY in "${failed.message} ${failed.error}")
            assertTrue("[redacted]" in failed.message.orEmpty(), failed.message)
            assertFalse(KEY in client.toString())
        }

    @Test
    fun aConnectionFailureIsAnHttpError() =
        runTest {
            val (client, _) = client(FakeReply.broken(ProviderError.Timeout))

            val failed = assertFailsWith<CloudException> { client.cancelRun("bc-1", "run-1") }

            assertEquals(CloudError.Http(ProviderError.Timeout), failed.error)
            assertIs<ProviderException>(failed.cause)
        }

    @Test
    fun aDroppedStreamResumesAfterTheLastEventWithoutDuplicates() =
        runTest {
            val status = "event: status\ndata: {\"status\":\"RUNNING\"}\n\n"
            val first = "${status}id: 1-0\nevent: assistant\ndata: {\"text\":\"one\"}\n\n"
            val rest =
                "id: 2-0\nevent: assistant\ndata: {\"text\":\"two\"}\n\nid: 3-0\nevent: result\n" +
                    "data: {\"runId\":\"run-1\",\"status\":\"FINISHED\"}\n\nid: 4-0\nevent: done\ndata: {}\n\n"
            val (client, wire) = client(sse(first), json(RUNNING), sse(status + rest))

            val events = client.streamRun("bc-1", "run-1").toList()

            assertEquals(5, events.size, "$events")
            assertEquals(StreamEvent.Status(RunStatus.RUNNING), events[0])
            assertEquals(listOf(StreamEvent.Assistant("one"), StreamEvent.Assistant("two")), events.subList(1, 3))
            assertIs<StreamEvent.Result>(events[3])
            assertEquals(StreamEvent.Done, events[4])
            val (opened, read, resumed) = wire.calls
            assertEquals("https://api.cursor.com/v1/agents/bc-1/runs/run-1/stream", opened.url)
            assertEquals("text/event-stream", opened.headers.single { it.name == "accept" }.value)
            assertFalse(opened.headers.any { it.name == "last-event-id" })
            assertEquals("https://api.cursor.com/v1/agents/bc-1/runs/run-1", read.url)
            assertEquals("1-0", resumed.headers.single { it.name == "last-event-id" }.value)
        }

    @Test
    fun aDroppedStreamOfAnEndedRunEnds() =
        runTest {
            val (client, wire) = client(sse("event: status\ndata: {\"status\":\"RUNNING\"}\n\n"), json(FINISHED))

            val events = client.streamRun("bc-1", "run-1").toList()

            assertEquals(listOf<StreamEvent>(StreamEvent.Status(RunStatus.RUNNING)), events)
            assertEquals(2, wire.calls.size)
        }

    @Test
    fun anExpiredStreamEndsTheFlow() =
        runTest {
            val (client, _) = client(FakeReply.error(410))

            assertEquals(emptyList(), client.streamRun("bc-1", "run-1").toList())
        }

    @Test
    fun aStreamGivesUpAfterThePolicysRetries() =
        runTest {
            val (client, wire) = client(FakeReply.error(503), FakeReply.error(503), FakeReply.error(503))

            val failed = assertFailsWith<CloudException> { client.streamRun("bc-1", "run-1").toList() }

            assertEquals(CloudError.Http(ProviderError.Overloaded), failed.error)
            assertEquals(3, wire.calls.size)
        }

    @Test
    fun aMalformedDocumentedFrameEndsTheStreamWithADecodeError() =
        runTest {
            val (client, _) = client(sse("event: status\ndata: {\"status\":7}\n\n"))

            val failed = assertFailsWith<CloudException> { client.streamRun("bc-1", "run-1").toList() }

            assertIs<CloudError.Decode>(failed.error)
        }

    @Test
    fun idsThatWouldChangeThePathAreRefused() {
        for (bad in listOf("", ".", "..", "a/b", "a?x=1", "a#b", "a b")) {
            val failed = assertFailsWith<CloudException>(bad) { CloudClient.id(bad) }
            assertIs<CloudError.InvalidId>(failed.error)
        }
        assertEquals("bc-1.x_2", CloudClient.id("bc-1.x_2"))
    }

    @Test
    fun aKeyThatCannotBeAHeaderIsAnAuthErrorBeforeAnyRequest() {
        val failed = assertFailsWith<ProviderException> { CloudClient(FakeTransport(), "bad\nkey") }

        assertEquals(ProviderError.Auth, failed.error)
    }

    private companion object {
        const val KEY = "crsr_test_key_0123456789"
        const val HALF = 0.5
        const val RUNNING = """{"id":"run-1","status":"RUNNING"}"""
        const val FINISHED = """{"id":"run-1","status":"FINISHED"}"""
    }
}
