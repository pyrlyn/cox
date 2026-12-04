package cox.models

/** One granted plugin's model declarations, as [Catalog.load] takes them. The caller passes granted plugins only. */
public data class PluginModels(
    /** The plugin's id: the tie-break between plugins, and the row's source. */
    public val plugin: String,
    /** The models it declares. */
    public val models: List<PluginModel>,
)

/** One model a plugin declares. */
public data class PluginModel(
    /** The model id, exactly as sent on the wire. */
    public val id: String,
    /** Its context window in tokens. */
    public val contextWindow: Int? = null,
    /** Its most output tokens. */
    public val maxOutput: Int? = null,
    /** What it costs. */
    public val price: PluginPrice? = null,
)

/** The rates a plugin declares for a model, in USD per million tokens. */
public data class PluginPrice(
    public val input: Double,
    public val output: Double,
    public val cacheRead: Double? = null,
    public val cacheWrite: Double? = null,
) {
    /**
     * As a price row. A missing cache rate is billed at the input rate: that can over-count a cache hit, but never
     * charges less than the provider does. The row has no verification date; its source names the plugin instead.
     */
    internal fun toPrice(
        plugin: String,
        id: String,
    ): Price =
        Price(
            id = id,
            input = input,
            output = output,
            cacheWrite = cacheWrite ?: input,
            cacheRead = cacheRead ?: input,
            verifiedOn = "",
            sourceUrl = RowSource.Plugin(plugin).toString(),
        )
}
