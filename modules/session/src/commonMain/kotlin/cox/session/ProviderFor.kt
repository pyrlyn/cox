package cox.session

import cox.models.Catalog
import cox.models.PriceTable
import cox.protocol.Config
import cox.protocol.Provider
import cox.protocol.ProviderId
import cox.protocol.ProviderSection
import cox.protocol.Providers
import cox.provider.Credentials
import cox.provider.HttpTransport
import cox.provider.Priced
import cox.provider.anthropic.AnthropicOptions
import cox.provider.anthropic.AnthropicProvider
import cox.provider.anthropic.CacheTtl
import cox.provider.openai.ChatProvider
import cox.provider.openai.OpenAiSection
import cox.provider.openai.ResponsesProvider

// What a section's window falls back to when neither it nor the catalog says: the archive's literals.
private const val ANTHROPIC_WINDOW = 200_000
private const val LMSTUDIO_WINDOW = 32_768
private const val OPENAI_WINDOW = 400_000

/**
 * The provider `tiers.code` names, priced: one client serves every tier of a session, and routing picks the model.
 * Every real client is wrapped in [Priced], so each call reaches the ledger with its cost. Keys come from
 * [credentials] only, so a test never reaches the real environment or keyring.
 */
public fun providerFor(
    config: Config,
    http: HttpTransport,
    credentials: Credentials,
): Provider = Priced(backendFor(config, http, credentials), PriceTable.builtin)

private fun backendFor(
    config: Config,
    http: HttpTransport,
    credentials: Credentials,
): Provider {
    val name = config.tiers.code.provider
    val section = config.providers.section(name) ?: throw SessionException(SessionError.UnknownProvider(name))
    val catalog = Catalog.load(config)
    val transport = section.transport()
    return when (name) {
        Providers.ANTHROPIC -> {
            val key = credentials.resolve(transport.apiKeyEnv, name)
            val window = catalog[config.tiers.code.model]?.contextWindow ?: ANTHROPIC_WINDOW
            val ttl = if (section.cacheTtl == CacheTtl.ONE_HOUR.wire) CacheTtl.ONE_HOUR else CacheTtl.FIVE_MINUTES
            AnthropicProvider(transport, key, http, AnthropicOptions(window, ttl, section.fallbacks))
        }

        // LM Studio's `/v1/messages` is the one of its endpoints that keeps tool calls, so it gets the Anthropic
        // wire. Its key is its own, never Anthropic's, and it needs none unless the server asks for one; the
        // server-side fallback is Anthropic's alone and never sent here.
        Providers.LMSTUDIO -> {
            val key = credentials.find(transport.apiKeyEnv, name)
            val model = section.model.ifEmpty { config.tiers.code.model }
            val window =
                section.contextWindow.takeIf { it > 0 } ?: catalog[model]?.contextWindow ?: LMSTUDIO_WINDOW
            AnthropicProvider(transport, key, http, AnthropicOptions(window))
        }

        // The Jev wire has no client in this build yet.
        Providers.TYPESAFE -> {
            throw SessionException(SessionError.NotBuilt(name))
        }

        Providers.OPENAI -> {
            val window = catalog[config.tiers.code.model]?.contextWindow ?: OPENAI_WINDOW
            openAiShaped(name, section, window, http, credentials)
        }

        // `local` and every compatible section: the section's `api` picks the wire.
        else -> {
            openAiShaped(name, section, section.contextWindow, http, credentials)
        }
    }
}

/**
 * The OpenAI-shaped client [ProviderSection.api] names for [owner]. A missing key builds a keyless client instead
 * of failing at startup: most compatible sections, and every local gateway, need none.
 */
private fun openAiShaped(
    owner: String,
    section: ProviderSection,
    window: Int,
    http: HttpTransport,
    credentials: Credentials,
): Provider {
    val transport = section.transport()
    val key = credentials.find(transport.apiKeyEnv, owner)
    return when (section.api) {
        ProviderSection.API_RESPONSES -> {
            ResponsesProvider(transport, key, http, OpenAiSection(ProviderId.OpenAi, section.models, window))
        }

        ProviderSection.API_CHAT -> {
            ChatProvider(transport, key, http, OpenAiSection(ProviderId.Local, section.models, window))
        }

        else -> {
            throw SessionException(SessionError.UnknownApi(section.api, owner))
        }
    }
}
