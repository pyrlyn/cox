package cox.provider.anthropic

import cox.protocol.Caps
import cox.protocol.ModelId
import cox.protocol.Provider
import cox.protocol.ProviderError
import cox.protocol.ProviderEvent
import cox.protocol.ProviderException
import cox.protocol.ProviderId
import cox.protocol.Request
import cox.protocol.Transport
import cox.provider.Credentials
import cox.provider.Header
import cox.provider.HttpCall
import cox.provider.HttpTransport
import cox.provider.RetryPolicy
import cox.provider.retrying
import cox.provider.streamed
import kotlinx.coroutines.flow.Flow

/** The Anthropic wire's own settings, beside the [Transport] every section has. */
public data class AnthropicOptions(
    /** The catalog's context window for the section's model; [Provider.capabilities] reports it as is. */
    public val maxContext: Int,
    /** The TTL written into every `cache_control` block. */
    public val cacheTtl: CacheTtl = CacheTtl.FIVE_MINUTES,
    /** Ask for the server-side model fallback, and send the beta header it needs. */
    public val fallbacks: Boolean = false,
    /**
     * Sent as `anthropic-workspace-id`; blank means unset. A key not scoped to a workspace gets a 400 on every call
     * unless this names one.
     */
    public val workspaceId: String? = null,
)

/**
 * The Anthropic Messages API, and any server that speaks it (LM Studio's `/v1/messages`).
 *
 * The provider reads neither the environment nor a keyring: [apiKey] arrives resolved, and `null` makes a keyless
 * client that sends no `x-api-key` at all, which is what LM Studio wants when it does not require authentication.
 */
public class AnthropicProvider(
    transport: Transport,
    private val apiKey: String?,
    private val http: HttpTransport,
    private val options: AnthropicOptions,
) : Provider {
    private val url = transport.baseUrl.trimEnd('/') + MESSAGES_PATH
    private val timeoutS = transport.timeoutS
    private val retry = RetryPolicy(maxRetries = transport.maxRetries)
    private val workspaceId = options.workspaceId?.trim()?.takeIf { it.isNotEmpty() }

    override val id: ProviderId = ProviderId.Anthropic

    override val capabilities: Caps =
        Caps(cache = true, thinking = true, serverTools = true, countTokens = true, maxContext = options.maxContext)

    /** Every Messages model takes base64 image blocks. */
    override fun acceptsImages(model: ModelId): Boolean = true

    override fun stream(request: Request): Flow<ProviderEvent> =
        retrying(retry) {
            streamed(http, call(request)) { AnthropicStream() }
        }

    /** Not implemented: `POST /v1/messages/count_tokens` takes the same body, and nothing calls it yet. */
    override suspend fun countTokens(request: Request): Int =
        throw ProviderException(ProviderError.Unsupported("anthropic count_tokens"))

    private fun call(request: Request): HttpCall {
        // No model switch reaches a provider, only the request, so a thinking block is never replayed from here.
        val config = AnthropicRequest.Config(ttl = options.cacheTtl, fallbacks = options.fallbacks)
        val body = AnthropicRequest.body(request, config)
        return HttpCall(url, headers(), body.toString(), timeoutS)
    }

    // `anthropic-beta` lists only the features in use: some betas are a 400 next to the wrong body shape.
    private fun headers(): List<Header> =
        listOfNotNull(
            Header("content-type", JSON),
            Header("anthropic-version", ANTHROPIC_VERSION),
            apiKey?.let(Credentials::apiKey),
            // A bad workspace id is a credential problem, like a bad key.
            workspaceId?.let { Header("anthropic-workspace-id", Credentials.checked(it)) },
            Header("anthropic-beta", FALLBACKS_BETA).takeIf { options.fallbacks },
        )

    public companion object {
        /** The API version cox pins; Anthropic requires it on every request. */
        public const val ANTHROPIC_VERSION: String = "2023-06-01"

        /**
         * The beta that gates the scalar `fallbacks: "default"`. The array form has a beta of its own, and either
         * header next to the other form is a 400, so only this one is ever sent.
         */
        public const val FALLBACKS_BETA: String = "server-side-fallback-2026-07-01"

        private const val MESSAGES_PATH = "/v1/messages"
        private const val JSON = "application/json"
    }
}
