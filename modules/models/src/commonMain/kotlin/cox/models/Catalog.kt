package cox.models

import cox.protocol.Config

/**
 * The merged model catalog: one row per model id. Layers apply in this order, each by id: the built-in rows, then
 * plugins' model declarations (which only fill), then a configuration's provider `models`, then the user's prices.
 * Immutable; a change makes a new catalog.
 */
public class Catalog internal constructor(
    internal val byId: Map<String, ModelRow>,
    /**
     * Plugin declarations that were ignored, one line each: a changed built-in value, or an id a plugin with a lower
     * id already declared. Returned rather than printed, so the caller shows them as notices and in diagnostics.
     */
    public val warnings: List<String>,
) {
    /** Every row, in the order the layers created them. */
    public val rows: Collection<ModelRow> get() = byId.values

    /** The row of the model [id], if any layer named it. */
    public operator fun get(id: String): ModelRow? = byId[id]

    /**
     * What the model [id] supports. Adaptive thinking comes from the model's name when its row does not declare it:
     * no data source declares it yet, and a name rule also covers a dated or preview id that has no row at all.
     */
    public fun capabilities(id: String): Capabilities {
        val declared = byId[id]?.capabilities ?: Capabilities()
        return declared.copy(adaptiveThinking = declared.adaptiveThinking ?: supportsAdaptiveThinking(id))
    }

    /** Every priced row as a price table, so a call to a model only a plugin prices is still costed. */
    public fun priceTable(): PriceTable = PriceTable(byId.values.mapNotNull { it.price })

    /**
     * This catalog with what a running local server reported for the model [id]: the context it actually loaded,
     * and whether the model was trained for tool use. It overrides every other layer, because the loaded window is
     * the one compaction must fit, whatever the model could support. A `null` keeps the row's value.
     */
    public fun withServed(
        id: String,
        contextWindow: Int?,
        tools: Boolean?,
    ): Catalog {
        val row = byId[id] ?: ModelRow(id, RowSource.Served)
        val served =
            row.copy(
                contextWindow = contextWindow ?: row.contextWindow,
                capabilities = row.capabilities.copy(tools = tools ?: row.capabilities.tools),
            )
        return Catalog(byId + (id to served), warnings)
    }

    /** Every layer above this one; split from [load] so a test can start from a built-in layer it shaped itself. */
    internal fun layered(
        config: Config,
        userPrices: List<Price>,
        plugins: List<PluginModels>,
    ): Catalog =
        CatalogBuilder(byId, warnings)
            .apply {
                overlayPlugins(plugins)
                for (section in config.providers.sections.values) {
                    section.models.forEach { overlayModel(it, RowSource.Config) }
                }
                overlayPrices(userPrices, RowSource.UserPrices)
            }.build()

    public companion object {
        /** The rows cox ships: every built-in provider section's models, priced by the built-in price table. */
        public val builtin: Catalog by lazy {
            CatalogBuilder(emptyMap(), emptyList())
                .apply {
                    BuiltinData.models.forEach { overlayModel(it.toProviderModel(), RowSource.Builtin) }
                    overlayPrices(BuiltinData.prices, RowSource.Builtin)
                }.build()
        }

        /**
         * The built-in rows, filled by [plugins], then overridden by [config]'s provider `models`, then by
         * [userPrices]. Reading and parsing the user's price file is the caller's job.
         */
        public fun load(
            config: Config,
            userPrices: List<Price> = emptyList(),
            plugins: List<PluginModels> = emptyList(),
        ): Catalog = builtin.layered(config, userPrices, plugins)
    }
}
