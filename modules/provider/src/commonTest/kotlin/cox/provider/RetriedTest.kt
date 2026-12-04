package cox.provider

import cox.protocol.Caps
import cox.protocol.Effort
import cox.protocol.Job
import cox.protocol.ModelId
import cox.protocol.Provider
import cox.protocol.ProviderError
import cox.protocol.ProviderEvent
import cox.protocol.ProviderException
import cox.protocol.ProviderId
import cox.protocol.Request
import cox.protocol.Thinking
import cox.protocol.Tier
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.milliseconds

internal fun sampleRequest(model: String = "m"): Request =
    Request(
        tier = Tier.CODE,
        job = Job.Main,
        model = ModelId(model),
        system = emptyList(),
        tools = emptyList(),
        messages = emptyList(),
        effort = Effort.HIGH,
        maxTokens = 1024,
        thinking = Thinking.OFF,
        cacheBreakpoints = emptyList(),
        stopSequences = emptyList(),
    )

class RetriedTest {
    // Overloaded every time, and counts the attempts.
    private class Down : Provider {
        var attempts = 0

        override val id: ProviderId = ProviderId.Plugin("down")
        override val capabilities: Caps =
            Caps(cache = false, thinking = false, serverTools = false, countTokens = false, maxContext = 1)

        override fun acceptsImages(model: ModelId): Boolean = model.value == "sees"

        override fun stream(request: Request): Flow<ProviderEvent> =
            flow {
                attempts += 1
                throw ProviderException(ProviderError.Overloaded)
            }

        override suspend fun countTokens(request: Request): Int = COUNTED
    }

    @Test
    fun aProviderWithNoBackoffOfItsOwnIsTriedMaxRetriesMoreTimes() =
        runTest {
            val down = Down()
            val retried = Retried(down, RetryPolicy(maxRetries = 2, base = 1.milliseconds), noise = { 0.0 })
            val seen = ArrayList<ProviderEvent>()

            val failure = assertFailsWith<ProviderException> { retried.stream(sampleRequest()).collect { seen += it } }

            assertEquals(ProviderError.Overloaded, failure.error)
            assertEquals(MAX_RETRIES + 1, down.attempts)
            assertEquals(listOf(1, 2), seen.map { (it as ProviderEvent.Retrying).attempt })
        }

    @Test
    fun everythingButTheStreamIsTheWrappedProvidersOwn() =
        runTest {
            val down = Down()
            val retried = Retried(down, RetryPolicy(maxRetries = 0))

            assertEquals(down.id to down.capabilities, retried.id to retried.capabilities)
            assertEquals(true to false, retried.acceptsImages(ModelId("sees")) to retried.acceptsImages(ModelId("m")))
            assertEquals(COUNTED, retried.countTokens(sampleRequest()))
            assertFailsWith<ProviderException> { retried.stream(sampleRequest()).toList() }
            assertEquals(1, down.attempts)
        }

    private companion object {
        const val MAX_RETRIES = 2
        const val COUNTED = 7
    }
}
