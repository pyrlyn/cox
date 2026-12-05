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
import cox.provider.sidecar.SidecarHost
import cox.provider.sidecar.SidecarWire

// What a section's window falls back to when neither it nor the catalog says: the archive's literals.
private const val ANTHROPIC_WINDOW = 200_000
private const val LMSTUDIO_WINDOW = 32_768
private const val OPENAI_WINDOW = 400_000

private const val GEMINI_HOST = "generativelanguage.googleapis.com"

/**
 * The provider `tiers.code` names, priced: one client serves every tier of a session, and routing picks the model.
 * Every real client is wrapped in [Priced], so each call reaches the ledger with its cost. Keys come from
 * [credentials] only, so a test never reaches the real environment or keyring.
 *
 * With a [sidecar], the calls of every section it can serve are made there, by Koog; the native client still says
 * what the section is (id, capabilities, token counts). Without one, or for a section it cannot serve, the native
 * wire makes them: it stays the fallback for a machine with no Java.
 */
public fun providerFor(
    config: Config,
    http: HttpTransport,
    credentials: Credentials,
    sidecar: SidecarHost? = null,
): Provider = Priced(backendFor(config, Reach(http, credentials, sidecar)), PriceTable.builtin)

// How a section's client reaches its server, and with which key: the same for every section of a config.
private class Reach(
    val http: HttpTransport,
    val credentials: Credentials,
    val sidecar: SidecarHost?,
)

private fun backendFor(
    config: Config,
    reach: Reach,
): Provider {
    val http = reach.http
    val credentials = reach.credentials
    val sidecar = reach.sidecar
    val name = config.tiers.code.provider
    val section = config.providers.section(name) ?: throw SessionException(SessionError.UnknownProvider(name))
    val catalog = Catalog.load(config)
    val transport = section.transport()
    return when (name) {
        Providers.ANTHROPIC -> {
            val key = credentials.resolve(transport.apiKeyEnv, name)
            val window = catalog[config.tiers.code.model]?.contextWindow ?: ANTHROPIC_WINDOW
            val ttl = if (section.cacheTtl == CacheTtl.ONE_HOUR.wire) CacheTtl.ONE_HOUR else CacheTtl.FIVE_MINUTES
            val native = AnthropicProvider(transport, key, http, AnthropicOptions(window, ttl, section.fallbacks))
            sidecar?.over(native, SidecarWire.ANTHROPIC, section, key) ?: native
        }

        // LM Studio's `/v1/messages` is the one of its endpoints that keeps tool calls, so it gets the Anthropic
        // wire. Its key is its own, never Anthropic's, and it needs none unless the server asks for one; the
        // server-side fallback is Anthropic's alone and never sent here.
        Providers.LMSTUDIO -> {
            val key = credentials.find(transport.apiKeyEnv, name)
            val model = section.model.ifEmpty { config.tiers.code.model }
            val window =
                section.contextWindow.takeIf { it > 0 } ?: catalog[model]?.contextWindow ?: LMSTUDIO_WINDOW
            val native = AnthropicProvider(transport, key, http, AnthropicOptions(window))
            // The sidecar is told what the native client was: no fallback, the default cache TTL.
            val sent = section.copy(fallbacks = false, cacheTtl = CacheTtl.FIVE_MINUTES.wire)
            sidecar?.over(native, SidecarWire.ANTHROPIC, sent, key) ?: native
        }

        // The Jev client lives in the `jev` plugin. A section a loaded plugin serves never gets here, so reaching this
        // arm means the plugin is absent, not granted, or the host runs no plugins.
        Providers.TYPESAFE -> {
            throw SessionException(MovedSections.notLoaded(name))
        }

        Providers.OPENAI -> {
            val window = catalog[config.tiers.code.model]?.contextWindow ?: OPENAI_WINDOW
            openAiShaped(name, section, window, reach)
        }

        // `local` and every compatible section: the section's `api` picks the wire.
        else -> {
            openAiShaped(name, section, section.contextWindow, reach)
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
    reach: Reach,
): Provider {
    val http = reach.http
    val transport = section.transport()
    val key = reach.credentials.find(transport.apiKeyEnv, owner)
    val (native, wire) =
        when (section.api) {
            ProviderSection.API_RESPONSES -> {
                ResponsesProvider(transport, key, http, OpenAiSection(ProviderId.OpenAi, section.models, window)) to
                    SidecarWire.RESPONSES
            }

            ProviderSection.API_CHAT -> {
                ChatProvider(transport, key, http, OpenAiSection(ProviderId.Local, section.models, window)) to
                    SidecarWire.CHAT
            }

            else -> {
                throw SessionException(SessionError.UnknownApi(section.api, owner))
            }
        }
    // Gemini's Chat endpoint signs each tool call, and Koog's Chat client drops the signature, so a replayed call
    // would be refused: those sections keep the native wire.
    val signed = GEMINI_HOST in section.baseUrl
    return reach.sidecar?.takeUnless { signed }?.over(native, wire, section, key) ?: native
}
