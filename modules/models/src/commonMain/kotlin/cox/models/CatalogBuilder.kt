package cox.models

import cox.protocol.ProviderModel

/** Merges one layer after another into catalog rows, by id. Used once per [Catalog] and then dropped. */
internal class CatalogBuilder(
    rows: Map<String, ModelRow>,
    warnings: List<String>,
) {
    private val rows = LinkedHashMap(rows)
    private val warnings = warnings.toMutableList()

    fun build(): Catalog = Catalog(rows.toMap(), warnings.toList())

    /**
     * Lays a configured model entry over its row. Only what the entry declares moves: an entry without a window, a
     * name, efforts or a capability keeps the row's, because a config that names a model to change one field must
     * not erase the others.
     */
    fun overlayModel(
        model: ProviderModel,
        source: RowSource,
    ) {
        val row = rowFor(model.id, source)
        val declared = Capabilities.declaredBy(model)
        rows[model.id] =
            row.copy(
                contextWindow = model.contextWindow.takeIf { it > 0 } ?: row.contextWindow,
                displayName = model.displayName ?: row.displayName,
                efforts = model.efforts.ifEmpty { row.efforts },
                capabilities =
                    row.capabilities.copy(
                        reasoningEffortParam = declared.reasoningEffortParam ?: row.capabilities.reasoningEffortParam,
                        images = declared.images ?: row.capabilities.images,
                    ),
            )
    }

    /** Sets the price of every row [prices] names, creating a row for an id no layer listed. */
    fun overlayPrices(
        prices: List<Price>,
        source: RowSource,
    ) {
        for (price in prices) {
            rows[price.id] = rowFor(price.id, source).copy(price = price)
        }
    }

    /**
     * A plugin only fills. A new id is taken whole, and plugins run in id order so the lower id keeps a contested
     * new id whatever order the caller passed them in. On an existing row a plugin sets only what is still missing;
     * a different value, above all a price, which would let a plugin rewrite what the ledger charges, is ignored with
     * a warning.
     */
    fun overlayPlugins(plugins: List<PluginModels>) {
        for (plugin in plugins.sortedBy { it.plugin }) {
            plugin.models.forEach { overlayPluginModel(plugin.plugin, it) }
        }
    }

    private fun overlayPluginModel(
        plugin: String,
        model: PluginModel,
    ) {
        val price = model.price?.toPrice(plugin, model.id)
        val row = rows[model.id]
        when {
            row == null -> {
                rows[model.id] =
                    ModelRow(
                        model.id,
                        RowSource.Plugin(plugin),
                        contextWindow = model.contextWindow,
                        maxOutput = model.maxOutput,
                        price = price,
                    )
            }

            row.source is RowSource.Plugin -> {
                warnings += "plugin $plugin also defines model ${model.id}; plugin ${row.source.id}'s row is kept"
            }

            else -> {
                fill(plugin, row, model, price)
            }
        }
    }

    private fun fill(
        plugin: String,
        row: ModelRow,
        model: PluginModel,
        price: Price?,
    ) {
        val conflicts =
            buildList {
                if (differs(row.contextWindow, model.contextWindow)) add("context window")
                if (differs(row.maxOutput, model.maxOutput)) add("max output")
                if (row.price != null && price != null && !row.price.sameRates(price)) add("price")
            }
        rows[model.id] =
            row.copy(
                contextWindow = row.contextWindow ?: model.contextWindow,
                maxOutput = row.maxOutput ?: model.maxOutput,
                price = row.price ?: price,
            )
        conflicts.forEach { warnings += "plugin $plugin tried to change the $it of ${model.id}" }
    }

    private fun differs(
        old: Int?,
        new: Int?,
    ): Boolean = old != null && new != null && old != new

    /** The row of [id]; [source] is used only when the row does not exist yet. */
    private fun rowFor(
        id: String,
        source: RowSource,
    ): ModelRow = rows[id] ?: ModelRow(id, source)
}
