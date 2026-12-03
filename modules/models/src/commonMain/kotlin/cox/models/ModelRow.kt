package cox.models

import cox.protocol.Effort

/** Everything the catalog knows about one model id. */
public data class ModelRow(
    /** The model id, exactly as sent on the wire. */
    public val id: String,
    /**
     * The layer that first created this row. A later layer that overrides or fills a field does not change it: a
     * built-in row a plugin filled is still built-in, which tells a reader the plugin could only fill it.
     */
    public val source: RowSource,
    /** What a person calls the model; a reader shows the id when this is `null`. */
    public val displayName: String? = null,
    /** The context window in tokens, once a layer supplied one. */
    public val contextWindow: Int? = null,
    /** The most output tokens, once a layer supplied it; only a plugin row does so far. */
    public val maxOutput: Int? = null,
    /** The efforts the model accepts; empty means any, the convention of a configured model entry. */
    public val efforts: List<Effort> = emptyList(),
    /** What the model is declared to support. */
    public val capabilities: Capabilities = Capabilities(),
    /** The price, once a price row or a plugin's declaration supplied one. */
    public val price: Price? = null,
)

/** Where a [ModelRow] came from. The text form is what diagnostics print. */
public sealed interface RowSource {
    /** The data cox ships. */
    public data object Builtin : RowSource {
        override fun toString(): String = "built-in"
    }

    /** A granted plugin's model declaration. */
    public data class Plugin(
        /** The plugin's id. */
        public val id: String,
    ) : RowSource {
        // The spelling a plugin's cost attribution uses too, so one search finds everything a plugin brought.
        override fun toString(): String = "plugin:$id"
    }

    /** A provider section's `models` in the user's or the project's configuration. */
    public data object Config : RowSource {
        override fun toString(): String = "config"
    }

    /** The user's price file. */
    public data object UserPrices : RowSource {
        override fun toString(): String = "user prices"
    }

    /** What a running local server reported. */
    public data object Served : RowSource {
        override fun toString(): String = "served"
    }
}
