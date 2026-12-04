package cox.models

import cox.protocol.Config
import cox.protocol.Effort
import cox.protocol.ProviderModel
import cox.protocol.ProviderSection
import cox.protocol.Providers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A configuration whose sections list exactly [sections]. */
internal fun configWith(vararg sections: Pair<String, List<ProviderModel>>): Config =
    Config(
        providers =
            Providers(
                sections =
                    sections.associate { (name, models) ->
                        name to
                            ProviderSection(models = models)
                    },
            ),
    )

/** A user price row with [input] as its input rate and 1 for the others. */
internal fun userPrice(
    id: String,
    input: Double,
) = Price(id, input, 1.0, 1.0, 1.0, "2026-01-01", "https://example.test")

class CatalogTest {
    private val haiku = "claude-haiku-4-5"

    @Test
    fun theBuiltinPricesAndWindowsTheDefaultModels() {
        val row = assertNotNull(Catalog.builtin[haiku])

        assertEquals(200_000, row.contextWindow)
        assertNotNull(row.price)
        assertEquals(RowSource.Builtin, row.source)
        assertEquals(listOf(Effort.LOW), row.efforts)
        assertEquals(true, row.capabilities.images)
    }

    @Test
    fun theBuiltinNamesClaudeSonnet5FromModelsDev() {
        assertEquals("Claude Sonnet 5", Catalog.builtin["claude-sonnet-5"]?.displayName)
    }

    @Test
    fun theBuiltinHasOneRowPerShippedModelInFileOrder() {
        val ids = Catalog.builtin.rows.map { it.id }

        assertEquals(24, ids.size)
        assertEquals(listOf("claude-haiku-4-5", "claude-sonnet-5", "claude-opus-5", "claude-fable-5-1"), ids.take(4))
        assertEquals(true, Catalog.builtin["gemini-3.8-flash"]?.capabilities?.reasoningEffortParam)
        assertNull(Catalog.builtin["qwen3-coder"]?.displayName)
    }

    @Test
    fun configModelsOverrideTheBuiltinContextWindowAndEfforts() {
        val config =
            configWith(Providers.ANTHROPIC to listOf(ProviderModel(haiku, 555_000, listOf(Effort.LOW, Effort.HIGH))))

        val row = assertNotNull(Catalog.load(config)[haiku])

        assertEquals(555_000, row.contextWindow)
        assertEquals(listOf(Effort.LOW, Effort.HIGH), row.efforts)
        assertNotNull(row.price, "the config layer leaves the price alone")
        assertEquals(RowSource.Builtin, row.source)
    }

    @Test
    fun emptyConfigEffortsDoNotEraseTheBuiltinEfforts() {
        // An empty list means any effort: an entry that does not mention efforts must not clear the row's.
        val config = configWith(Providers.ANTHROPIC to listOf(ProviderModel(haiku, 555_000)))

        assertEquals(Catalog.builtin[haiku]?.efforts, Catalog.load(config)[haiku]?.efforts)
    }

    @Test
    fun aConfigEntryWithoutAWindowKeepsTheBuiltinOne() {
        val config = configWith(Providers.ANTHROPIC to listOf(ProviderModel(haiku, images = false)))

        val row = assertNotNull(Catalog.load(config)[haiku])

        assertEquals(200_000, row.contextWindow)
        assertEquals(false, row.capabilities.images)
    }

    @Test
    fun aConfigEntryWithoutANameKeepsTheBuiltinOneAndANewIdHasNone() {
        val config =
            configWith(
                Providers.ANTHROPIC to listOf(ProviderModel("claude-sonnet-5", 555_000)),
                Providers.LOCAL to listOf(ProviderModel("qwen3-coder-next", 32_768)),
            )

        val catalog = Catalog.load(config)

        assertEquals("Claude Sonnet 5", catalog["claude-sonnet-5"]?.displayName)
        val added = assertNotNull(catalog["qwen3-coder-next"])
        assertNull(added.displayName)
        assertEquals(RowSource.Config, added.source)
    }

    @Test
    fun aConfigEntryDeclaresTheReasoningEffortParameter() {
        val config =
            configWith(Providers.LOCAL to listOf(ProviderModel("qwen3-coder", 32_768, reasoningEffort = true)))

        val catalog = Catalog.load(config)

        assertEquals(true, catalog["qwen3-coder"]?.capabilities?.reasoningEffortParam)
        assertNull(catalog[haiku]?.capabilities?.reasoningEffortParam, "a built-in Anthropic row declares nothing")
    }

    @Test
    fun theUserPriceFileOverridesBothTheBuiltinAndTheConfigLayers() {
        val config = configWith(Providers.ANTHROPIC to listOf(ProviderModel(haiku, 555_000)))

        val row = assertNotNull(Catalog.load(config, userPrices = listOf(userPrice(haiku, 42.0)))[haiku])

        // The user file carries no window, so the config's still stands; only the price moves.
        assertEquals(555_000, row.contextWindow)
        assertEquals(42.0, row.price?.input)
    }

    @Test
    fun aUserPriceForAModelNoLayerListsStillGetsARow() {
        val row =
            assertNotNull(
                Catalog.load(Config(), userPrices = listOf(userPrice("brand-new-model", 7.0)))["brand-new-model"],
            )

        assertNull(row.contextWindow)
        assertEquals(7.0, row.price?.input)
        assertEquals(RowSource.UserPrices, row.source)
    }

    @Test
    fun aServedContextOverridesTheConfigAndKeepsThePrice() {
        val config = configWith(Providers.LOCAL to listOf(ProviderModel(haiku, 1_000)))

        val served = Catalog.load(config).withServed(haiku, 251_648, tools = true)

        val row = assertNotNull(served[haiku])
        assertEquals(251_648, row.contextWindow)
        assertEquals(true, row.capabilities.tools)
        assertNotNull(row.price, "a server report touches no price")
        // A server that reports nothing leaves the row alone.
        assertEquals(row, served.withServed(haiku, null, null)[haiku])
    }

    @Test
    fun aServedReportForAnUnlistedModelMakesAServedRow() {
        val row = assertNotNull(Catalog.builtin.withServed("loaded-model", 8_192, tools = false)["loaded-model"])

        assertEquals(RowSource.Served, row.source)
        assertEquals(8_192, row.contextWindow)
        assertNull(Catalog.builtin["loaded-model"], "the catalog it came from is unchanged")
    }

    @Test
    fun adaptiveThinkingMatchesTheListedPrefixesOnly() {
        assertTrue(supportsAdaptiveThinking("claude-sonnet-5"))
        // A prefix, not an exact match: a dated or preview suffix still matches.
        assertTrue(supportsAdaptiveThinking("claude-sonnet-5-20260115"))
        assertFalse(supportsAdaptiveThinking(haiku))
        assertFalse(supportsAdaptiveThinking("gpt-5.1"))
    }

    @Test
    fun capabilitiesFillAdaptiveThinkingFromTheModelName() {
        val sonnet = Catalog.builtin.capabilities("claude-sonnet-5")

        assertEquals(true, sonnet.adaptiveThinking)
        assertEquals(true, sonnet.images)
        assertEquals(false, Catalog.builtin.capabilities(haiku).adaptiveThinking)
        assertEquals(Capabilities(adaptiveThinking = true), Catalog.builtin.capabilities("claude-opus-5-preview"))
        assertNull(Catalog.builtin["claude-sonnet-5"]?.capabilities?.adaptiveThinking, "rows still declare nothing")
    }

    @Test
    fun rowSourcesPrintTheirDiagnosticNames() {
        val names =
            listOf(RowSource.Builtin, RowSource.Plugin("jev"), RowSource.Config, RowSource.UserPrices, RowSource.Served)

        assertEquals(listOf("built-in", "plugin:jev", "config", "user prices", "served"), names.map { it.toString() })
    }
}
