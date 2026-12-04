package cox.models

// Model-id prefixes that take Anthropic's adaptive `thinking` field. Older models want an explicit token budget
// instead, which cox never sends, so an unlisted model simply gets no `thinking` field. A prefix, not a row field:
// no data source declares this yet, and a prefix also matches a dated or preview id that has no catalog row.
private val ADAPTIVE_THINKING_PREFIXES =
    listOf(
        "claude-opus-5",
        "claude-sonnet-5",
        "claude-haiku-5",
        "claude-fable-5",
        "claude-mythos-5",
        "claude-opus-4-6",
        "claude-opus-4-7",
        "claude-opus-4-8",
        "claude-sonnet-4-6",
    )

/** Whether the model [modelId] takes Anthropic's adaptive `thinking` field. */
public fun supportsAdaptiveThinking(modelId: String): Boolean =
    ADAPTIVE_THINKING_PREFIXES.any { modelId.startsWith(it) }
