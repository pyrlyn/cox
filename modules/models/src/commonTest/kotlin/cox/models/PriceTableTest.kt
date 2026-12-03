package cox.models

import cox.protocol.Effort
import cox.protocol.Job
import cox.protocol.ModelId
import cox.protocol.ProviderId
import cox.protocol.Providers
import cox.protocol.SessionId
import cox.protocol.Tier
import cox.protocol.Tiers
import cox.protocol.Usage
import cox.protocol.UsageRow
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PriceTableTest {
    private val table = PriceTable.builtin

    private fun usage(
        input: Int,
        output: Int,
        cacheRead: Int = 0,
        cacheWrite: Int = 0,
    ) = Usage(input, output, cacheRead, cacheWrite, estimated = false, costUsd = 0.0, latencyMs = 100)

    private fun assertClose(
        want: Double,
        got: Double,
    ) = assertTrue(abs(want - got) < 0.0001, "want $want, got $got")

    @Test
    fun theBuiltinTableHasEveryRowTheArchiveShippedAndTheTierModels() {
        assertEquals(24, table.prices.size)
        val ids = table.prices.map { it.id }
        for (id in listOf("claude-haiku-4-5", "claude-sonnet-5", "claude-opus-5", "claude-fable-5-1", "jev-latest")) {
            assertTrue(id in ids, id)
        }
    }

    @Test
    fun aBuiltinRowKeepsItsRatesDateAndSource() {
        val haiku = assertNotNull(table.priceFor(ModelId("claude-haiku-4-5")))

        assertEquals(
            Price("claude-haiku-4-5", 1.0, 5.0, 1.25, 0.1, "2026-09-02", "https://platform.claude.com/docs/pricing"),
            haiku,
        )
    }

    @Test
    fun everyModelTheDefaultTiersAndSectionsNameHasARowAndAPrice() {
        // The ledger must price every model a user can route to without a price file of their own.
        val pinned =
            Providers.BUILTIN.values
                .map { it.model }
                .filter { it.isNotEmpty() }
        val named = Tier.entries.map { Tiers()[it].model } + pinned
        for (id in named) {
            assertNotNull(Catalog.builtin[id], "no catalog row for `$id`")
            assertNotNull(table.priceFor(ModelId(id)), "no price for `$id`")
        }
        for (row in Catalog.builtin.rows) {
            assertNotNull(row.price, "built-in model `${row.id}` has no price")
        }
    }

    @Test
    fun costMatchesTheHandComputedSum() {
        val price = assertNotNull(table.priceFor(ModelId("claude-haiku-4-5")))

        val cost = table.cost(usage(1_000_000, 100_000, cacheRead = 50_000, cacheWrite = 30_000), price)

        // $1 input + $0.50 output + 30k at $1.25/M cache write + 50k at $0.10/M cache read.
        assertClose(1.5425, cost)
    }

    @Test
    fun anUnknownModelIsEstimatedAndWarnedAboutOnce() {
        val unknown = ModelId("claude-unknown-42")
        val warned = mutableSetOf<ModelId>()

        assertNull(table.priceFor(unknown))
        assertTrue(table.needsWarning(unknown, warned))
        assertFalse(table.needsWarning(unknown, warned))
        assertTrue(table.needsWarning(ModelId("claude-other-99"), warned))
        assertFalse(table.needsWarning(ModelId("claude-haiku-4-5"), warned), "a priced model is never warned about")
    }

    @Test
    fun applyCostsAPricedModelAndFlagsAnUnpricedOne() {
        val priced = table.apply(ModelId("claude-haiku-4-5"), usage(1_000_000, 100_000))
        val unpriced = table.apply(ModelId("no-such-model"), usage(1_000_000, 100_000).copy(costUsd = 3.0))

        assertClose(1.5, priced.costUsd)
        assertFalse(priced.estimated)
        assertEquals(0.0, unpriced.costUsd)
        assertTrue(unpriced.estimated)
    }

    @Test
    fun theFirstRowOfAnIdWins() {
        val first = Price("m", 1.0, 1.0, 1.0, 1.0, "2026-01-01", "first")

        assertEquals(first, PriceTable(listOf(first, first.copy(sourceUrl = "second"))).priceFor(ModelId("m")))
    }

    private fun row(
        provider: ProviderId,
        model: String,
        effort: Effort,
    ) = UsageRow(SessionId.new(), 3, Job.Main, Tier.CODE, provider, ModelId(model), effort, usage(1_000_000, 100_000))

    @Test
    fun aPricedLedgerRowCarriesTheCostAndItsIdentity() {
        val unpriced = row(ProviderId.Anthropic, "claude-haiku-4-5", Effort.LOW)

        val priced = unpriced.priced(table)

        assertEquals(unpriced.copy(usage = priced.usage), priced)
        // 1M input at $1/M plus 100k output at $5/M.
        assertClose(1.5, priced.usage.costUsd)
        assertFalse(priced.usage.estimated)
    }

    @Test
    fun aLedgerRowForAnUnknownModelCostsNothingAndIsEstimated() {
        val priced = row(ProviderId.Local, "some-local-model", Effort.HIGH).priced(table)

        assertEquals(0.0, priced.usage.costUsd)
        assertTrue(priced.usage.estimated)
        assertEquals(1_000_000, priced.usage.inputTokens)
    }
}
