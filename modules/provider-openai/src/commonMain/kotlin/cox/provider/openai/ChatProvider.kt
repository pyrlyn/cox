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
import cox.provider.HttpCall
import cox.provider.HttpTransport
import cox.provider.RetryPolicy
import cox.provider.retrying
import cox.provider.streamed
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

/**
 * A client of Chat Completions (`POST <base>/chat/completions`) for any section with `api = "chat"`: local servers
 * and every compatible gateway. [apiKey] is already resolved by the caller; `null` sends no `Authorization` header,
 * which is what most local servers want.
 */
public class ChatProvider(
    transport: Transport,
    apiKey: String?,
    private val http: HttpTransport,
    private val section: OpenAiSection,
) : Provider {
    private val endpoint = OpenAiEndpoint(transport, apiKey)

    internal val retry: RetryPolicy get() = endpoint.retry

    override val id: ProviderId get() = section.id

    override val capabilities: Caps =
        Caps(cache = false, thinking = true, serverTools = false, countTokens = false, maxContext = section.maxContext)

    // One server hosts vision and text-only models, and the text-only ones reject an image part, so only a listed
    // model that declares images takes them.
    override fun acceptsImages(model: ModelId): Boolean = section.declared(model.value).images == true

    override fun stream(request: Request): Flow<ProviderEvent> =
        flow {
            val call = endpoint.post(PATH, ChatRequest.body(request, section.declared(request.model.value)))
            emitAll(retrying(retry) { streamed(http, call) { ChatStream() } })
        }

    // Local servers have no counting endpoint; the caller falls back to its estimate.
    override suspend fun countTokens(request: Request): Int =
        throw ProviderException(ProviderError.Unsupported("count_tokens"))

    private companion object {
        const val PATH = "/chat/completions"
    }
}
