package cox.session

import cox.models.Catalog
import cox.models.PluginModel
import cox.models.PluginModels
import cox.models.PluginPrice
import cox.pluginapi.ModelDecl
import cox.pluginhost.LivePlugins
import cox.pluginhost.PluginSections
import cox.pluginhost.SectionTable
import cox.pluginhost.modelRows
import cox.pluginhost.providerRows
import cox.pluginhost.providers
import cox.protocol.Config
import cox.protocol.Provider
import cox.protocol.ProviderSection
import cox.provider.Credentials
import cox.provider.Priced
import cox.provider.Retried
import cox.provider.RetryPolicy
import cox.tokens.estimate
import kotlin.time.Duration.Companion.seconds

/** [config] with the plugins' provider sections added, the sections plugins serve, and why any row was skipped. */
internal class PluginProviders(
    val config: Config,
    /**
     * Each section a plugin serves (`api = "plugin"`), retried and priced as every other client is, with the plugins'
     * own `[[models]]` rows in the price table.
     */
    val served: Map<String, Provider>,
    val warnings: List<String>,
)

/**
 * The provider side of the started plugins (the archive's `provider::merge` and `backends`): their declarative
 * chat/responses rows become sections of the config, and each `api = "plugin"` row a provider the session can route
 * to, named in `providers.abi`. Keys come from [credentials] only; a user's `[providers.<name>]` table wins over the
 * plugin's row field by field.
 */
internal fun pluginProviders(
    config: Config,
    live: LivePlugins,
    credentials: Credentials,
): PluginProviders {
    val sections = config.providers.sections
    val (declared, skipped) = PluginSections.declarative(config.providers, live.providerRows())
    val (served, unserved) =
        live.providers(
            key = { envVar, section -> credentials.find(envVar, section) },
            table = { name -> sections[name]?.let(::table) },
            estimate = { estimate(it).tokens },
        )
    val providers = config.providers.copy(sections = sections + declared, abi = config.providers.abi + served.keys)
    val merged = config.copy(providers = providers)
    // A served section's models are usually the plugin's own, which no built-in row prices: without its rows every
    // call would cost nothing and slip past the budget.
    val catalog = Catalog.load(merged, plugins = live.modelRows().map { (id, models) -> pluginModels(id, models) })
    val prices = catalog.priceTable()
    // A plugin's provider has no backoff of its own; it takes its section's retry count.
    val wrapped =
        served.mapValues { (name, provider) ->
            val retries = sections[name]?.maxRetries ?: ProviderSection.DEFAULT_MAX_RETRIES
            Priced(Retried(provider, RetryPolicy(retries)), prices)
        }
    // The catalog's conflict warnings stay out: the built-in rows still carry `jev-latest`, which the archive dropped
    // when Jev became a plugin, so every Jev session would warn that the plugin tried to change it.
    return PluginProviders(merged, wrapped, skipped + unserved)
}

private fun pluginModels(
    plugin: String,
    models: List<ModelDecl>,
): PluginModels =
    PluginModels(
        plugin,
        models.map { model ->
            PluginModel(
                id = model.id,
                contextWindow = model.contextWindow?.let(::tokens),
                maxOutput = model.maxOutput?.let(::tokens),
                price = model.price?.let { PluginPrice(it.input, it.output, it.cacheRead, it.cacheWrite) },
            )
        },
    )

// A manifest's count is unsigned; one past the catalog's range is as good as unbounded.
private fun tokens(count: UInt): Int = count.coerceAtMost(Int.MAX_VALUE.toUInt()).toInt()

private fun table(section: ProviderSection): SectionTable =
    SectionTable(section.baseUrl, section.apiKeyEnv, section.timeoutS.seconds, section.model)
