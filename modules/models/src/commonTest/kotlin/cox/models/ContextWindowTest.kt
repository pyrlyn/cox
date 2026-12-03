package cox.models

import cox.protocol.ProviderModel
import cox.protocol.ProviderSection
import cox.protocol.Providers
import kotlin.test.Test
import kotlin.test.assertEquals

class ContextWindowTest {
    private val catalog = Catalog.builtin

    private fun builtin(name: String) = Providers.BUILTIN.getValue(name)

    @Test
    fun aKnownModelTakesItsRowWindow() {
        assertEquals(
            1_000_000,
            catalog.contextWindow(Providers.ANTHROPIC, builtin(Providers.ANTHROPIC), "claude-sonnet-5"),
        )
        assertEquals(400_000, catalog.contextWindow(Providers.OPENAI, builtin(Providers.OPENAI), "gpt-5.1"))
        assertEquals(128_000, catalog.contextWindow(Providers.TYPESAFE, builtin(Providers.TYPESAFE), "jev-latest"))
    }

    @Test
    fun anUnknownModelFallsBackToWhatEachSectionUsedBeforeTheCatalog() {
        assertEquals(200_000, catalog.contextWindow(Providers.ANTHROPIC, builtin(Providers.ANTHROPIC), "claude-custom"))
        assertEquals(400_000, catalog.contextWindow(Providers.OPENAI, builtin(Providers.OPENAI), "gpt-custom"))
        assertEquals(128_000, catalog.contextWindow(Providers.TYPESAFE, builtin(Providers.TYPESAFE), "jev-custom"))
        assertEquals(32_768, catalog.contextWindow(Providers.LMSTUDIO, builtin(Providers.LMSTUDIO), "loaded-model"))
    }

    @Test
    fun aDefaultSectionWindowDoesNotHideTheAnthropicFallback() {
        // A configured section that does not mention its window still carries the generic default of 32k.
        assertEquals(200_000, catalog.contextWindow(Providers.ANTHROPIC, ProviderSection(), "claude-custom"))
    }

    @Test
    fun lmStudioPutsItsOwnWindowFirstThenTheServedReportThenTheFloor() {
        val pinned = ProviderSection(contextWindow = 16_384)

        assertEquals(16_384, catalog.contextWindow(Providers.LMSTUDIO, pinned, "loaded-model"))
        val served = catalog.withServed("loaded-model", 65_536, tools = true)
        assertEquals(65_536, served.contextWindow(Providers.LMSTUDIO, builtin(Providers.LMSTUDIO), "loaded-model"))
    }

    @Test
    fun aCompatibleSectionTakesTheModelRowThenItsOwnWindow() {
        val deepseek = ProviderSection(contextWindow = 64_000)

        assertEquals(1_000_000, catalog.contextWindow("deepseek", deepseek, "deepseek-v4-pro"))
        assertEquals(64_000, catalog.contextWindow("deepseek", deepseek, "deepseek-unknown"))
        assertEquals(32_768, catalog.contextWindow("deepseek", ProviderSection(contextWindow = 0), "deepseek-unknown"))
    }

    @Test
    fun aConfiguredModelWindowIsWhatTheLocalSectionReports() {
        val config = configWith(Providers.LOCAL to listOf(ProviderModel("qwen3-coder-next", 131_072)))

        assertEquals(
            131_072,
            Catalog.load(config).contextWindow(Providers.LOCAL, builtin(Providers.LOCAL), "qwen3-coder-next"),
        )
    }
}
