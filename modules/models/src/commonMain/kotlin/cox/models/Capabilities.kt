package cox.models

import cox.protocol.ProviderModel

/**
 * What a model is known to support. Every field is `null` until a data source says so: "not declared" and "no"
 * are different answers, and a wire treats them differently.
 */
public data class Capabilities(
    /** Accepts tool definitions on a request. */
    public val tools: Boolean? = null,
    /** Sends extended or adaptive thinking. */
    public val adaptiveThinking: Boolean? = null,
    /** Accepts a reasoning-effort parameter on the Chat wire. */
    public val reasoningEffortParam: Boolean? = null,
    /** Accepts image input. */
    public val images: Boolean? = null,
) {
    public companion object {
        /**
         * What a configured model entry declares. A wire that holds only its section's entries and the catalog
         * merge both read it here, so the two cannot disagree.
         */
        public fun declaredBy(model: ProviderModel): Capabilities =
            Capabilities(reasoningEffortParam = model.reasoningEffort, images = model.images)
    }
}
