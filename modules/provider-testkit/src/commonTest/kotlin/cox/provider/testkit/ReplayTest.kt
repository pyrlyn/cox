package cox.provider.testkit

import cox.protocol.Effort
import cox.protocol.Job
import cox.protocol.ModelId
import cox.protocol.ProviderError
import cox.protocol.ProviderEvent
import cox.protocol.ProviderException
import cox.protocol.Request
import cox.protocol.Thinking
import cox.protocol.Tier
import cox.protocol.Usage
import cox.provider.HttpCall
import cox.provider.StreamMachine
import cox.provider.text
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ReplayTest {
    private val request =
        Request(
            tier = Tier.CODE,
            job = Job.Main,
            model = ModelId("claude-sonnet-5"),
            system = emptyList(),
            tools = emptyList(),
            messages = emptyList(),
            effort = Effort.HIGH,
            maxTokens = 1024,
            thinking = Thinking.OFF,
            cacheBreakpoints = emptyList(),
            stopSequences = emptyList(),
        )

    // The smallest wire: every frame is one piece of text.
    private class Lines : StreamMachine {
        private var frames = 0

        override fun feed(
            event: String?,
            data: String,
        ): List<ProviderEvent> {
            frames += 1
            return listOf(ProviderEvent.TextDelta(data))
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
    fun everyCallIsAnsweredFromTheNextRecordedBody() =
        runTest {
            val replay = Replay(listOf("data: Hello\n\n", "data: again\n\ndata: and again\n\n")) { Lines() }

            val first = replay.stream(request).toList()
            val second = replay.stream(request).toList()

            assertEquals(ProviderEvent.TextDelta("Hello"), first.first())
            assertEquals(1, (first.last() as ProviderEvent.Usage).usage.outputTokens)
            assertEquals(2, (second.last() as ProviderEvent.Usage).usage.outputTokens)
        }

    @Test
    fun aCallWithNoBodyLeftIsACassetteMiss() =
        runTest {
            val replay = Replay(emptyList()) { Lines() }

            val failure = assertFailsWith<ProviderException> { replay.stream(request).toList() }
            val count = assertFailsWith<ProviderException> { replay.countTokens(request) }

            assertEquals(true, (failure.error as ProviderError.Unsupported).feature.startsWith("cassette miss:"))
            assertEquals(ProviderError.Unsupported("replay count_tokens"), count.error)
        }

    @Test
    fun theScriptedTransportAnswersInOrderAndKeepsEveryCall() =
        runTest {
            val transport = FakeTransport(FakeReply.body("abcdefg", chunkBytes = 3), FakeReply.broken())
            val first = HttpCall("https://example.test/a", body = "{}", timeoutS = 1)
            val second = HttpCall("https://example.test/b", timeoutS = 1)

            val text = transport.exchange(first) { it.text() }
            val broken = assertFailsWith<ProviderException> { transport.exchange(second) { it.text() } }
            val ranOut = assertFailsWith<ProviderException> { transport.exchange(second) { it.text() } }

            assertEquals("abcdefg", text)
            assertEquals(ProviderError.Network, broken.error)
            assertEquals(true, ranOut.error is ProviderError.Unsupported)
            assertEquals(listOf(first, second, second), transport.calls)
            assertEquals(1, transport.closed)
        }
}
