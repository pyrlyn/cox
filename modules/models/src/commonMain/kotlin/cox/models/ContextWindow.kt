package cox.models

import cox.protocol.ProviderSection
import cox.protocol.Providers

// What a section assumes when neither its configuration nor the catalog knows the model: the value each section
// used before the catalog existed. Anthropic, OpenAI and TypeSafe have no window of their own in the configuration;
// every OpenAI-compatible section does.
private const val ANTHROPIC_FALLBACK = 200_000
private const val OPENAI_FALLBACK = 400_000
private const val TYPESAFE_FALLBACK = 128_000

/**
 * The context window, in tokens, of [model] sent through the provider section [sectionName] configured as
 * [section].
 *
 * LM Studio puts its own `context_window` first, because a value there is what the user loaded the model with; 0
 * means ask the catalog, which a server report ([Catalog.withServed]) has already overridden. Every other
 * OpenAI-compatible section takes the model's row first and its own window as the fallback. A positive window
 * always wins over a missing or zero one.
 */
public fun Catalog.contextWindow(
    sectionName: String,
    section: ProviderSection,
    model: String,
): Int {
    val fromRow = this[model]?.contextWindow?.takeIf { it > 0 }
    val fromSection = section.contextWindow.takeIf { it > 0 }
    return when (sectionName) {
        Providers.ANTHROPIC -> fromRow ?: ANTHROPIC_FALLBACK
        Providers.OPENAI -> fromRow ?: OPENAI_FALLBACK
        Providers.TYPESAFE -> fromRow ?: TYPESAFE_FALLBACK
        Providers.LMSTUDIO -> fromSection ?: fromRow ?: ProviderSection.DEFAULT_CONTEXT_WINDOW
        else -> fromRow ?: fromSection ?: ProviderSection.DEFAULT_CONTEXT_WINDOW
    }
}
