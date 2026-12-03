package cox.provider.openai

import cox.models.Capabilities
import cox.protocol.ProviderId
import cox.protocol.ProviderModel
import cox.protocol.ProviderSection
import cox.protocol.Transport
import cox.provider.Credentials
import cox.provider.Header
import cox.provider.HttpCall
import cox.provider.RetryPolicy
import kotlinx.serialization.json.JsonObject

/** What an OpenAI-shaped wire needs to know about the config section it serves. */
public data class OpenAiSection(
    /** The backend the usage ledger records. */
    public val id: ProviderId,
    /** The models the section lists. */
    public val models: List<ProviderModel> = emptyList(),
    /** The context window of a model the section does not list. */
    public val contextWindow: Int = ProviderSection.DEFAULT_CONTEXT_WINDOW,
) {
    /** The roomiest listed window, which drives the compaction trigger; the fallback when none says. */
    public val maxContext: Int
        get() = models.maxOfOrNull { it.contextWindow }?.takeIf { it > 0 } ?: contextWindow

    /** The window of [model] when the section lists it with one, else the fallback. */
    public fun contextFor(model: String): Int =
        models.firstOrNull { it.id == model }?.contextWindow?.takeIf { it > 0 } ?: contextWindow

    /** What the entry for [model] declares; nothing at all for a model the section does not list. */
    public fun declared(model: String): Capabilities =
        models.firstOrNull { it.id == model }?.let(Capabilities::declaredBy) ?: Capabilities()
}

/**
 * Where an OpenAI-shaped section is reached. A `null` key sends no `Authorization` header at all: local servers
 * ignore or warn on one, and OpenRouter-style gateways are why a key can be set.
 */
internal class OpenAiEndpoint(
    private val transport: Transport,
    private val apiKey: String?,
) {
    val retry: RetryPolicy = RetryPolicy(maxRetries = transport.maxRetries)

    /** A POST of [body] to [path] under the base URL. A key that cannot be a header value is `Auth`. */
    fun post(
        path: String,
        body: JsonObject,
    ): HttpCall =
        HttpCall(
            url = transport.baseUrl.trimEnd('/') + path,
            headers = listOfNotNull(Header("content-type", JSON), apiKey?.let(Credentials::bearer)),
            body = body.toString(),
            timeoutS = transport.timeoutS,
        )

    private companion object {
        const val JSON = "application/json"
    }
}
