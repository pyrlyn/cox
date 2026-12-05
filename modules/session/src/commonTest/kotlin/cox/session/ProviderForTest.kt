package cox.session

import cox.protocol.Config
import cox.protocol.ProviderError
import cox.protocol.ProviderException
import cox.protocol.ProviderId
import cox.protocol.ProviderModel
import cox.protocol.ProviderSection
import cox.protocol.Providers
import cox.provider.Credentials
import cox.provider.testkit.FakeTransport
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

// A49: no test reaches the real environment or keyring; both are handed in.
private val NO_KEY = Credentials({ null }, { null })
private val A_KEY = Credentials({ "sk-test" }, { null })

private const val DEEPSEEK_WINDOW = 1_000_000
private const val BIG_WINDOW = 1_000_000
private const val ANTHROPIC_FLOOR = 200_000
private const val LMSTUDIO_FLOOR = 32_768
private const val LMSTUDIO_CONFIGURED = 65_536

class ProviderForTest {
    private val http = FakeTransport()

    private fun Config.onCode(
        provider: String,
        model: String = tiers.code.model,
    ): Config = copy(tiers = tiers.copy(code = tiers.code.copy(provider = provider, model = model)))

    private fun Config.withSection(
        name: String,
        section: ProviderSection,
    ): Config = copy(providers = providers.copy(sections = providers.sections + (name to section)))

    private fun deepseek(api: String): Config =
        Config()
            .withSection(
                "deepseek",
                ProviderSection(
                    baseUrl = "https://api.deepseek.com",
                    apiKeyEnv = "DEEPSEEK_API_KEY",
                    api = api,
                    model = "deepseek-v4-pro",
                    contextWindow = DEEPSEEK_WINDOW,
                ),
            ).onCode("deepseek", "deepseek-v4-pro")

    @Test
    fun aCustomChatSectionBuildsWithoutAKey() {
        val provider = providerFor(deepseek(ProviderSection.API_CHAT), http, NO_KEY)
        assertEquals(ProviderId.Local, provider.id)
        assertEquals(DEEPSEEK_WINDOW, provider.capabilities.maxContext)
    }

    @Test
    fun aCustomResponsesSectionBuildsTheResponsesClient() {
        assertEquals(ProviderId.OpenAi, providerFor(deepseek(ProviderSection.API_RESPONSES), http, NO_KEY).id)
    }

    @Test
    fun anUnknownNameOrApiFailsAtStartupNotMidTurn() {
        val name = assertFailsWith<SessionException> { providerFor(Config().onCode("weird"), http, NO_KEY) }
        assertEquals("unknown provider `weird` in tiers.code", name.message)
        val api = assertFailsWith<SessionException> { providerFor(deepseek("smoke-signals"), http, NO_KEY) }
        assertEquals(
            "unknown api `smoke-signals` for provider `deepseek` (want \"chat\" or \"responses\")",
            api.message,
        )
    }

    @Test
    fun everyBuiltInSectionBuildsItsOwnKind() {
        assertEquals(ProviderId.Anthropic, providerFor(Config(), http, A_KEY).id)
        assertEquals(ProviderId.OpenAi, providerFor(Config().onCode(Providers.OPENAI), http, A_KEY).id)
        assertEquals(ProviderId.Local, providerFor(Config().onCode(Providers.LOCAL), http, A_KEY).id)
    }

    @Test
    fun anthropicWithoutAKeyIsAnAuthError() {
        val e = assertFailsWith<ProviderException> { providerFor(Config(), http, NO_KEY) }
        assertIs<ProviderError.Auth>(e.error)
    }

    @Test
    fun typesafeWithoutItsPluginNamesThePluginAndHowToInstallIt() {
        val e = assertFailsWith<SessionException> { providerFor(Config().onCode(Providers.TYPESAFE), http, A_KEY) }
        assertEquals(SessionError.PluginNotLoaded("typesafe", "jev"), e.error)
        assertEquals(
            "provider `typesafe` is provided by plugin jev, not loaded; build `plugins/jev` and run " +
                "`cox plugin install <dir>`",
            e.message,
        )
    }

    @Test
    fun lmstudioBuildsKeyedAndKeylessOnTheAnthropicWire() {
        val config = Config().onCode(Providers.LMSTUDIO, "prism-ml/bonsai-27b")
        assertEquals(ProviderId.Anthropic, providerFor(config, http, NO_KEY).id)
        val keyed = providerFor(config, http, A_KEY)
        assertEquals(ProviderId.Anthropic, keyed.id)
        // The literal floor: no configured window and no catalog row for this model.
        assertEquals(LMSTUDIO_FLOOR, keyed.capabilities.maxContext)
    }

    @Test
    fun aConfiguredLmstudioWindowWins() {
        val config =
            Config()
                .withSection(Providers.LMSTUDIO, lmstudio().copy(contextWindow = LMSTUDIO_CONFIGURED))
                .onCode(Providers.LMSTUDIO, "prism-ml/bonsai-27b")
        assertEquals(LMSTUDIO_CONFIGURED, providerFor(config, http, NO_KEY).capabilities.maxContext)
    }

    @Test
    fun anthropicReportsTheConfiguredModelsWindow() {
        val big = ProviderModel("claude-big-1m", contextWindow = BIG_WINDOW)
        val config =
            Config()
                .withSection(Providers.ANTHROPIC, anthropic().copy(models = listOf(big)))
                .onCode(Providers.ANTHROPIC, "claude-big-1m")
        assertEquals(BIG_WINDOW, providerFor(config, http, A_KEY).capabilities.maxContext)
    }

    @Test
    fun anthropicFallsBackTo200kForAnUnknownModel() {
        val config = Config().onCode(Providers.ANTHROPIC, "claude-totally-unlisted")
        assertEquals(ANTHROPIC_FLOOR, providerFor(config, http, A_KEY).capabilities.maxContext)
    }

    private fun anthropic(): ProviderSection = Providers.BUILTIN.getValue(Providers.ANTHROPIC)

    private fun lmstudio(): ProviderSection = Providers.BUILTIN.getValue(Providers.LMSTUDIO)
}
