package cox.models

import cox.protocol.Config
import cox.protocol.ModelId
import cox.protocol.ProviderModel
import cox.protocol.Providers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PluginLayerTest {
    private val haiku = "claude-haiku-4-5"

    private fun jev(vararg models: PluginModel) = listOf(PluginModels("jev", models.toList()))

    private fun price(input: Double) = PluginPrice(input = input, output = 1.0)

    @Test
    fun aPluginCannotOverrideABuiltinPrice() {
        val before = Catalog.builtin[haiku]?.price

        val catalog = Catalog.load(Config(), plugins = jev(PluginModel(haiku, price = price(0.001))))

        val row = assertNotNull(catalog[haiku])
        assertEquals(before, row.price)
        assertEquals(RowSource.Builtin, row.source)
        assertEquals(listOf("plugin jev tried to change the price of claude-haiku-4-5"), catalog.warnings)
    }

    @Test
    fun aPluginWithTheSameRatesRaisesNoWarning() {
        val builtin = assertNotNull(Catalog.builtin[haiku]?.price)
        val same = PluginPrice(builtin.input, builtin.output, builtin.cacheRead, builtin.cacheWrite)

        assertEquals(emptyList(), Catalog.load(Config(), plugins = jev(PluginModel(haiku, price = same))).warnings)
    }

    @Test
    fun aPluginFillsAMissingContextWindow() {
        val base =
            Catalog(
                Catalog.builtin.byId.mapValues { (id, row) ->
                    if (id ==
                        haiku
                    ) {
                        row.copy(contextWindow = null)
                    } else {
                        row
                    }
                },
                emptyList(),
            )
        val plugins = jev(PluginModel(haiku, contextWindow = 64_000, maxOutput = 8_000))

        val catalog = base.layered(Config(), emptyList(), plugins)

        val row = assertNotNull(catalog[haiku])
        assertEquals(64_000, row.contextWindow)
        assertEquals(8_000, row.maxOutput)
        // Filled, not taken over: still a built-in row, and nothing to warn about.
        assertEquals(RowSource.Builtin, row.source)
        assertEquals(emptyList(), catalog.warnings)
    }

    @Test
    fun aPluginThatChangesABuiltinWindowIsWarnedAbout() {
        val catalog = Catalog.load(Config(), plugins = jev(PluginModel(haiku, contextWindow = 64_000)))

        assertEquals(200_000, catalog[haiku]?.contextWindow)
        assertEquals(listOf("plugin jev tried to change the context window of claude-haiku-4-5"), catalog.warnings)
    }

    @Test
    fun aPluginRowForANewIdIsTakenWhole() {
        val catalog =
            Catalog.load(
                Config(),
                plugins = jev(PluginModel("acme-coder", contextWindow = 64_000, price = price(0.042))),
            )

        val row = assertNotNull(catalog["acme-coder"])
        assertEquals(64_000, row.contextWindow)
        assertEquals(RowSource.Plugin("jev"), row.source)
        val rowPrice = assertNotNull(row.price)
        // No cache rates declared: billed at the input rate, never below it.
        assertEquals(listOf(0.042, 0.042, 0.042), listOf(rowPrice.input, rowPrice.cacheRead, rowPrice.cacheWrite))
        assertEquals("plugin:jev", rowPrice.sourceUrl)
        assertEquals("", rowPrice.verifiedOn)
    }

    @Test
    fun thePriceTableCostsAPluginOnlyModel() {
        val table = Catalog.load(Config(), plugins = jev(PluginModel("acme-coder", price = price(0.042)))).priceTable()

        assertEquals(0.042, table.priceFor(ModelId("acme-coder"))?.input)
        assertTrue(table.priceFor(ModelId("jev-latest")) != null, "built-in rows stay")
    }

    @Test
    fun configAndUserPricesOverrideAPluginRow() {
        val config = configWith(Providers.TYPESAFE to listOf(ProviderModel("acme-coder", 128_000)))

        val catalog =
            Catalog.load(
                config,
                userPrices = listOf(userPrice("acme-coder", 9.0)),
                plugins = jev(PluginModel("acme-coder", contextWindow = 64_000)),
            )

        val row = assertNotNull(catalog["acme-coder"])
        assertEquals(128_000, row.contextWindow)
        assertEquals(9.0, row.price?.input)
        assertEquals(RowSource.Plugin("jev"), row.source)
        assertEquals(emptyList(), catalog.warnings)
    }

    @Test
    fun forAModelTwoPluginsDeclareTheLowerPluginIdWins() {
        // Passed higher id first: the order the caller hands them in must not decide the winner.
        val plugins =
            listOf(
                PluginModels("zeta", listOf(PluginModel("shared-model", contextWindow = 1_000))),
                PluginModels("alpha", listOf(PluginModel("shared-model", contextWindow = 2_000))),
            )

        val catalog = Catalog.load(Config(), plugins = plugins)

        val row = assertNotNull(catalog["shared-model"])
        assertEquals(2_000, row.contextWindow)
        assertEquals(RowSource.Plugin("alpha"), row.source)
        assertEquals(
            listOf("plugin zeta also defines model shared-model; plugin alpha's row is kept"),
            catalog.warnings,
        )
    }
}
