package cox.provider.openai

import cox.protocol.Caps
import cox.protocol.ModelId
import cox.protocol.Provider
import cox.protocol.ProviderError
import cox.protocol.ProviderEvent
import cox.protocol.ProviderException
import cox.protocol.ProviderId
import cox.protocol.Request
import cox.protocol.Transport
import cox.provider.HttpTransport
import cox.provider.RetryPolicy
import cox.provider.retrying
import cox.provider.streamed
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

/**
 * A client of the Responses API (`POST <base>/responses`): what OpenAI's own models speak, and any section with
 * `api = "responses"`. [apiKey] is already resolved by the caller; `null` sends no `Authorization` header.
 */
public class ResponsesProvider(
    transport: Transport,
    apiKey: String?,
    private val http: HttpTransport,
    private val section: OpenAiSection,
) : Provider {
    private val endpoint = OpenAiEndpoint(transport, apiKey)

    internal val retry: RetryPolicy get() = endpoint.retry

    override val id: ProviderId get() = section.id

    // Reasoning summaries are not surfaced as thinking, so this wire does not claim thinking.
    override val capabilities: Caps =
        Caps(cache = false, thinking = false, serverTools = false, countTokens = false, maxContext = section.maxContext)

    // OpenAI's own models take `input_image`.
    override fun acceptsImages(model: ModelId): Boolean = true

    /** The context window of [model]; see [OpenAiSection.contextFor]. */
    public fun contextFor(model: String): Int = section.contextFor(model)

    override fun stream(request: Request): Flow<ProviderEvent> =
        flow {
            val call = endpoint.post(PATH, ResponsesRequest.body(request))
            emitAll(retrying(retry) { streamed(http, call) { ResponsesStream() } })
        }

    // The Responses API has no counting endpoint this wire uses; the caller falls back to its estimate.
    override suspend fun countTokens(request: Request): Int =
        throw ProviderException(ProviderError.Unsupported("count_tokens"))

    private companion object {
        const val PATH = "/responses"
    }
}
