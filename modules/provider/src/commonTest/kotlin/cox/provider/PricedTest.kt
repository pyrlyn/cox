package cox.provider

import cox.models.PriceTable
import cox.protocol.Caps
import cox.protocol.ProviderEvent
import cox.protocol.ProviderId
import cox.protocol.Request
import cox.protocol.StopReason
import cox.protocol.Usage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PricedTest {
    private val tokens =
        Usage(
            inputTokens = 1_000_000,
            outputTokens = 100_000,
            cacheReadTokens = 0,
            cacheWriteTokens = 0,
            estimated = false,
            costUsd = 0.0,
            latencyMs = 50,
        )

    // Reports fixed tokens and no cost, the way every real backend does.
    private inner class TokensOnly : cox.protocol.Provider {
        override val id: ProviderId = ProviderId.Anthropic
        override val capabilities: Caps =
            Caps(cache = true, thinking = false, serverTools = false, countTokens = false, maxContext = WINDOW)

        override fun stream(request: Request): Flow<ProviderEvent> =
            flowOf(ProviderEvent.Stop(StopReason.EndTurn), ProviderEvent.Usage(tokens))

        override suspend fun countTokens(request: Request): Int = 0
    }

    private suspend fun pricedUsage(model: String): Pair<List<ProviderEvent>, Usage> {
        val events = Priced(TokensOnly(), PriceTable.builtin).stream(sampleRequest(model)).toList()
        return events to (events.last() as ProviderEvent.Usage).usage
    }

    @Test
    fun theUsageOfACallCarriesItsCostAndNothingElseChanges() =
        runTest {
            val (events, usage) = pricedUsage("claude-haiku-4-5")

            // Haiku: 1M input at $1/M and 100k output at $5/M.
            assertTrue(abs(usage.costUsd - HAIKU_COST) < TOLERANCE, "${usage.costUsd}")
            assertEquals(tokens, usage.copy(costUsd = 0.0))
            assertEquals(ProviderEvent.Stop(StopReason.EndTurn), events.first())
        }

    @Test
    fun aModelWithNoPriceCostsNothingAndIsMarkedEstimated() =
        runTest {
            val (_, usage) = pricedUsage("no-such-model")

            assertEquals(0.0 to true, usage.costUsd to usage.estimated)
            assertEquals(tokens.inputTokens, usage.inputTokens)
        }

    @Test
    fun everythingButTheStreamIsTheWrappedProvidersOwn() {
        val inner = TokensOnly()
        val priced = Priced(inner, PriceTable.builtin)

        assertEquals(inner.id to inner.capabilities, priced.id to priced.capabilities)
    }

    private companion object {
        const val WINDOW = 200_000
        const val HAIKU_COST = 1.5
        const val TOLERANCE = 0.0001
    }
}
