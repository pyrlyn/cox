package cox.models

import cox.protocol.Effort

/** The request shape a provider speaks. */
public enum class Api {
    /** Anthropic Messages: `output_config.effort` and `thinking`. */
    ANTHROPIC,

    /** OpenAI Responses: `reasoning.effort`. */
    RESPONSES,

    /** OpenAI Chat Completions and the servers that speak it: a top-level `reasoning_effort`. */
    CHAT,

    /** TypeSafe Jev: a decision model with no effort field. */
    JEV,
}

/** What a wire sends for a request's effort. */
public data class WireEffort(
    /** The level to send, as the router already clamped it. */
    public val effort: Effort,
    /** Anthropic only: send adaptive thinking when the tier asks for thinking. */
    public val adaptiveThinking: Boolean = false,
)

/**
 * The effort [api] sends for [effort] on a model with [caps], or `null` when that wire sends no effort at all.
 *
 * The one effort map: it sits beside the catalog because the answer depends on what a model's row declares, so no
 * wire decides for itself. Anthropic and Responses always send one. Chat sends one only for a model that declares
 * the parameter, because servers that speak Chat do not all accept it.
 */
public fun effortFor(
    api: Api,
    effort: Effort,
    caps: Capabilities,
): WireEffort? =
    when (api) {
        Api.ANTHROPIC -> WireEffort(effort, adaptiveThinking = caps.adaptiveThinking == true)
        Api.RESPONSES -> WireEffort(effort)
        Api.CHAT -> if (caps.reasoningEffortParam == true) WireEffort(effort) else null
        Api.JEV -> null
    }
