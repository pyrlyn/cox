package cox.provider

import cox.protocol.ProviderError
import cox.protocol.ProviderEvent
import cox.protocol.ProviderException
import cox.protocol.Usage
import cox.provider.testkit.FakeReply
import cox.provider.testkit.FakeTransport
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalCoroutinesApi::class)
class StreamedTest {
    private val call = HttpCall("https://example.test/v1/stream", body = "{}", timeoutS = 120)

    // Says every frame back as text and counts the frames as output tokens; `bad` is a frame it cannot read.
    private class Echo : StreamMachine {
        private var frames = 0

        override fun feed(
            event: String?,
            data: String,
        ): List<ProviderEvent> {
            frames += 1
            if (data == "bad") throw ProviderException(ProviderError.Parse(frames.toLong()))
            return listOf(ProviderEvent.TextDelta(if (event == null) data else "$event=$data"))
        }

        override fun usage(): Usage =
            Usage(
                inputTokens = 0,
                outputTokens = frames,
                cacheReadTokens = 0,
                cacheWriteTokens = 0,
                estimated = false,
                costUsd = 0.0,
                latencyMs = 0,
            )
    }

    @Test
    fun aStreamedAnswerGoesThroughTheMachineAndEndsWithItsUsage() =
        runTest {
            val transport = FakeTransport(FakeReply.body("event: a\ndata: one\n\ndata: two\n\n", chunkBytes = 5))

            val events =
                streamed(transport, call, testTimeSource) { Echo() }
                    .onEach { delay(10.milliseconds) }
                    .toList()

            val usage = (events.last() as ProviderEvent.Usage).usage
            assertEquals(
                listOf<ProviderEvent>(ProviderEvent.TextDelta("a=one"), ProviderEvent.TextDelta("two")),
                events.dropLast(1),
            )
            assertEquals(2, usage.outputTokens)
            assertEquals(20, usage.latencyMs)
            assertEquals(listOf(call), transport.calls)
        }

    // A machine that still holds something when the body ends: live and replayed, it comes out before the usage.
    @Test
    fun whatTheEndOfTheBodyCompletesComesOutBeforeTheUsage() =
        runTest {
            val closing =
                object : StreamMachine by Echo() {
                    override fun finish(): List<ProviderEvent> = listOf(ProviderEvent.ToolUseEnd)
                }
            val body = "data: one\n\n"

            val live = streamed(FakeTransport(FakeReply.body(body)), call, testTimeSource) { closing }.toList()

            assertEquals(listOf(ProviderEvent.TextDelta("one"), ProviderEvent.ToolUseEnd), live.dropLast(1))
            assertTrue(live.last() is ProviderEvent.Usage)
            assertEquals(live.dropLast(1), closing.replay(body).dropLast(1))
        }

    @Test
    fun aFailedStatusIsItsErrorAndTheBodyIsNeverReadAsAStream() =
        runTest {
            val limited = FakeReply.error(429, headers = mapOf("retry-after" to "12"))
            val rejected = FakeReply.error(400, """{"error":{"message":"no such model"}}""")

            val first =
                assertFailsWith<ProviderException> { streamed(FakeTransport(limited), call) { Echo() }.toList() }
            val second =
                assertFailsWith<ProviderException> { streamed(FakeTransport(rejected), call) { Echo() }.toList() }

            assertEquals(ProviderError.RateLimited(12), first.error)
            assertEquals(ProviderError.BadRequest("no such model"), second.error)
        }

    @Test
    fun aConnectionThatFailsIsTheTransportsError() =
        runTest {
            val transport = FakeTransport(FakeReply.broken(ProviderError.Timeout))

            val failure = assertFailsWith<ProviderException> { streamed(transport, call) { Echo() }.toList() }

            assertEquals(ProviderError.Timeout, failure.error)
        }

    @Test
    fun aFrameTheMachineCannotReadEndsTheCallAfterWhatCameBefore() =
        runTest {
            val transport = FakeTransport(FakeReply.body("data: fine\n\ndata: bad\n\ndata: never\n\n"))
            val seen = mutableListOf<ProviderEvent>()

            val failure =
                assertFailsWith<ProviderException> { streamed(transport, call) { Echo() }.collect { seen += it } }

            assertEquals(ProviderError.Parse(2), failure.error)
            assertEquals(listOf<ProviderEvent>(ProviderEvent.TextDelta("fine")), seen)
        }

    @Test
    fun cancellingTheCollectorDropsTheConnection() =
        runTest {
            val hanging = FakeReply(chunks = listOf("data: first\n\n".encodeToByteArray()), hangs = true)
            val transport = FakeTransport(hanging)
            val seen = mutableListOf<ProviderEvent>()

            val reading = launch { streamed(transport, call) { Echo() }.collect { seen += it } }
            runCurrent()
            assertEquals(0, transport.closed)
            reading.cancel()
            reading.join()

            assertEquals(listOf<ProviderEvent>(ProviderEvent.TextDelta("first")), seen)
            assertEquals(1, transport.closed)
            assertTrue(reading.isCancelled)
        }

    @Test
    fun aFailedAttemptIsRetriedAsAWholeNewCall() =
        runTest {
            val transport = FakeTransport(FakeReply.error(503), FakeReply.body("data: ok\n\n"))
            var machines = 0
            val attempt = {
                streamed(transport, call) {
                    machines += 1
                    Echo()
                }
            }

            val events = retrying(RetryPolicy(base = 1.milliseconds), { 0.5 }, attempt).toList()

            assertEquals(ProviderEvent.Retrying(1, afterMs = 1), events.first())
            assertEquals(ProviderEvent.TextDelta("ok"), events[1])
            assertEquals(2, transport.calls.size)
            assertEquals(1, machines)
        }

    @Test
    fun aRecordedBodyReplaysToTheSameEvents() {
        val events = Echo().replay("event: a\ndata: one\n\ndata: two\n\n")

        assertEquals(3, events.size)
        assertEquals(ProviderEvent.TextDelta("a=one"), events.first())
        assertEquals(2, (events.last() as ProviderEvent.Usage).usage.outputTokens)
    }

    @Test
    fun theWholeBodyOfAnAnswerReadsAsText() =
        runTest {
            val transport = FakeTransport(FakeReply.body("héllo — 日本語", chunkBytes = 3))

            val text = transport.exchange(HttpCall("https://example.test/models", timeoutS = 1)) { it.text() }

            assertEquals("héllo — 日本語", text)
            assertEquals(HttpCall.GET, transport.calls.single().method)
            assertEquals(HttpCall.POST, call.method)
        }
}
