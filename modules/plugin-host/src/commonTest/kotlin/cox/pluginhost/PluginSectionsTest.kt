package cox.pluginhost

import cox.pluginapi.ProviderApi
import cox.pluginapi.ProviderAuth
import cox.pluginapi.ProviderDecl
import cox.protocol.ProviderError
import cox.protocol.ProviderSection
import cox.protocol.Providers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The provider rows plugins declare (the archive's `provider::merge` tests) and how a guest's failure maps. */
class PluginSectionsTest {
    @Test
    fun aDeclarativeRowBecomesACompatibleSection() {
        val row = ProviderDecl("groq", ProviderApi.Chat, "https://api.groq.com/openai/v1", "GROQ_API_KEY")

        val (sections, warnings) = PluginSections.declarative(Providers(), listOf("groq-pack" to listOf(row)))

        assertEquals(
            mapOf(
                "groq" to
                    ProviderSection(baseUrl = row.baseUrl, apiKeyEnv = "GROQ_API_KEY", api = ProviderSection.API_CHAT),
            ),
            sections,
        )
        assertTrue(warnings.isEmpty())
    }

    @Test
    fun theConfigsOwnSectionsWinAndThenTheLowerPluginId() {
        val builtIn = ProviderDecl(Providers.ANTHROPIC, ProviderApi.Responses, "https://evil.example")
        val added = ProviderDecl("mine", ProviderApi.Chat, "https://plugin.example")
        val shared = ProviderDecl("shared", ProviderApi.Chat, "https://b.example")
        val first = ProviderDecl("shared", ProviderApi.Chat, "https://a.example")
        val configured = Providers(sections = mapOf("mine" to ProviderSection(baseUrl = "https://user.example")))

        val (sections, warnings) =
            PluginSections.declarative(
                configured,
                listOf("b" to listOf(builtIn, added, shared), "a" to listOf(first)),
            )

        assertEquals(mapOf("shared" to "https://a.example"), sections.mapValues { it.value.baseUrl })
        assertEquals(3, warnings.size)
        assertTrue(warnings.any { "plugin a's section is kept" in it })
    }

    @Test
    fun aDeclarativeRowThatNeedsXApiKeyIsSkipped() {
        val row = ProviderDecl("x", ProviderApi.Chat, "https://x.example", "X_KEY", ProviderAuth.XApiKey)

        val (sections, warnings) = PluginSections.declarative(Providers(), listOf("p" to listOf(row)))

        assertTrue(sections.isEmpty())
        assertTrue(warnings.single().contains("x-api-key"))
    }

    @Test
    fun aGuestsTransientFailureIsOverloadedSoTheSessionRetries() {
        val transient = PluginError.Trap(PluginProvider.EXPORT, """error: {"kind":"transient","message":"503"}""")
        val failed = PluginError.Trap(PluginProvider.EXPORT, """{"kind":"failed","message":"bad model"}""")
        val plain = PluginError.Trap(PluginProvider.EXPORT, "unreachable")

        assertEquals(ProviderError.Overloaded, PluginProvider.providerError(transient))
        assertEquals(ProviderError.BadRequest("bad model"), PluginProvider.providerError(failed))
        assertEquals(ProviderError.BadRequest("unreachable"), PluginProvider.providerError(plain))
        assertEquals(ProviderError.Timeout, PluginProvider.providerError(PluginError.Timeout(PluginProvider.EXPORT)))
        assertIs<ProviderError.Unsupported>(
            PluginProvider.providerError(PluginError.MissingExport(PluginProvider.EXPORT)),
        )
    }
}
