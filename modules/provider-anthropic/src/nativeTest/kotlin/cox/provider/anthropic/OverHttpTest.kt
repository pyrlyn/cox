package cox.provider.anthropic

import cox.protocol.ProviderException
import cox.protocol.Transport
import cox.provider.HttpTransport
import cox.provider.KitTransport
import cox.provider.testkit.FakeReply
import cox.provider.testkit.FakeTransport
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import loopback.LoopbackServer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Every recorded stream, served by a local server through the platform engine, gives the replay's events. */
class OverHttpTest {
    private fun provider(
        baseUrl: String,
        http: HttpTransport,
    ) = AnthropicProvider(
        Transport(baseUrl = baseUrl, apiKeyEnv = "", timeoutS = TIMEOUT_S, maxRetries = 0),
        "sk-test",
        http,
        AnthropicOptions(maxContext = MAX_CONTEXT),
    )

    @Test
    fun eachCassetteGivesTheSameEventsOverHttpAsInReplay() =
        runBlocking {
            val names =
                SseFixtures.files.keys
                    .filter { it.endsWith(SSE) }
                    .sorted()
            assertTrue(names.isNotEmpty())
            for (name in names) {
                val body = SseFixtures.files.getValue(name)
                val replayed = provider(REPLAY_URL, FakeTransport(FakeReply.body(body))).outcome()
                val served =
                    LoopbackServer { served(body) }.use { server ->
                        KitTransport.platform().use { http ->
                            provider("${server.url}/", http).outcome()
                        }
                    }
                assertEquals(replayed, served, name)
            }
        }

    // A recorded failure must fail the same way, so the outcome is compared, not just the events.
    private suspend fun AnthropicProvider.outcome(): Any =
        try {
            withoutLatency(normalizeToolIds(stream(minimalRequest()).toList()))
        } catch (e: ProviderException) {
            e.error
        }

    private fun served(body: String): ByteArray {
        val bytes = body.encodeToByteArray()
        val head =
            "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\n" +
                "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        return head.encodeToByteArray() + bytes
    }

    private companion object {
        const val SSE = ".sse"
        const val TIMEOUT_S = 10
        const val MAX_CONTEXT = 200_000
        const val REPLAY_URL = "https://api.anthropic.com/"
    }
}
