package cox.provider.sidecar.jvm

import ai.koog.http.client.KoogHttpClient
import ai.koog.prompt.executor.clients.LLMClient
import ai.koog.prompt.executor.clients.anthropic.AnthropicClientSettings
import ai.koog.prompt.executor.clients.anthropic.AnthropicLLMClient
import ai.koog.prompt.executor.clients.openai.OpenAIChatParams
import ai.koog.prompt.executor.clients.openai.OpenAIClientSettings
import ai.koog.prompt.executor.clients.openai.OpenAILLMClient
import ai.koog.prompt.executor.clients.openai.OpenAIResponsesParams
import ai.koog.prompt.llm.LLMCapability
import ai.koog.prompt.llm.LLMProvider
import ai.koog.prompt.llm.LLModel
import ai.koog.prompt.params.LLMParams
import cox.protocol.ProviderId
import cox.protocol.ProviderSection
import cox.protocol.Request
import cox.provider.anthropic.AnthropicProvider
import cox.provider.openai.OpenAiSection
import cox.provider.sidecar.OpenParams
import cox.provider.sidecar.SidecarWire
import kotlinx.serialization.json.JsonObject

/** How one vendor wire is driven through Koog: its client, its model, its headers, its patch and its tap. */
internal sealed class Wire {
    /** Whether the prompt is written the way both OpenAI wires take it. */
    abstract val openAi: Boolean

    abstract fun headers(open: OpenParams): Map<String, String>

    abstract fun client(
        http: KoogHttpClient,
        model: LLModel,
        section: ProviderSection,
    ): LLMClient

    abstract fun model(request: Request): LLModel

    abstract fun params(request: Request): LLMParams

    abstract fun patch(
        body: JsonObject,
        request: Request,
        section: ProviderSection,
    ): JsonObject

    abstract fun tap(): Tap

    // Koog leaves `tool_choice` out without it; cox always sends `auto` with tools.
    protected fun choice(request: Request): LLMParams.ToolChoice? =
        LLMParams.ToolChoice.Auto.takeIf { request.tools.isNotEmpty() }

    data object Anthropic : Wire() {
        override val openAi: Boolean = false

        override fun headers(open: OpenParams): Map<String, String> =
            buildMap {
                put("anthropic-version", AnthropicProvider.ANTHROPIC_VERSION)
                open.apiKey?.let { put("x-api-key", it) }
                if (open.section.fallbacks) put("anthropic-beta", AnthropicProvider.FALLBACKS_BETA)
            }

        override fun client(
            http: KoogHttpClient,
            model: LLModel,
            section: ProviderSection,
        ): LLMClient = AnthropicLLMClient(AnthropicClientSettings(mapOf(model to model.id), section.baseUrl), http)

        override fun model(request: Request): LLModel =
            LLModel(
                LLMProvider.Anthropic,
                request.model.value,
                listOf(LLMCapability.Completion, LLMCapability.Tools, LLMCapability.Vision.Image),
            )

        override fun params(request: Request): LLMParams =
            LLMParams(maxTokens = request.maxTokens, toolChoice = choice(request))

        override fun patch(
            body: JsonObject,
            request: Request,
            section: ProviderSection,
        ): JsonObject = Patches.anthropic(body, request, section)

        override fun tap(): Tap = AnthropicTap()
    }

    /** Both OpenAI wires: Koog picks Responses or Chat by the params' type and the model's endpoint. */
    abstract class OpenAi(
        private val endpoint: LLMCapability.OpenAIEndpoint,
    ) : Wire() {
        override val openAi: Boolean = true

        override fun headers(open: OpenParams): Map<String, String> =
            open.apiKey
                ?.let {
                    mapOf("Authorization" to "Bearer $it")
                }.orEmpty()

        // cox's base URL already ends in the API version (`…/v1`), so the paths start below it.
        override fun client(
            http: KoogHttpClient,
            model: LLModel,
            section: ProviderSection,
        ): LLMClient =
            OpenAILLMClient(
                OpenAIClientSettings(
                    baseUrl = section.baseUrl,
                    chatCompletionsPath = "chat/completions",
                    responsesAPIPath = "responses",
                ),
                http,
            )

        override fun model(request: Request): LLModel =
            LLModel(
                LLMProvider.OpenAI,
                request.model.value,
                listOf(LLMCapability.Completion, LLMCapability.Tools, LLMCapability.Vision.Image, endpoint),
            )
    }

    data object Responses : OpenAi(LLMCapability.OpenAIEndpoint.Responses) {
        override fun params(request: Request): LLMParams =
            OpenAIResponsesParams(maxTokens = request.maxTokens, toolChoice = choice(request))

        override fun patch(
            body: JsonObject,
            request: Request,
            section: ProviderSection,
        ): JsonObject = Patches.responses(body, request)

        override fun tap(): Tap = ResponsesTap()
    }

    data object Chat : OpenAi(LLMCapability.OpenAIEndpoint.Completions) {
        override fun params(request: Request): LLMParams =
            OpenAIChatParams(maxTokens = request.maxTokens, toolChoice = choice(request))

        // The section's own list says whether the model takes an effort, as it does for the native Chat wire.
        override fun patch(
            body: JsonObject,
            request: Request,
            section: ProviderSection,
        ): JsonObject {
            val caps =
                OpenAiSection(
                    ProviderId.Local,
                    section.models,
                    section.contextWindow,
                ).declared(request.model.value)
            return Patches.chat(body, request, caps)
        }

        override fun tap(): Tap = ChatTap()
    }

    companion object {
        fun of(wire: SidecarWire): Wire =
            when (wire) {
                SidecarWire.ANTHROPIC -> Anthropic
                SidecarWire.RESPONSES -> Responses
                SidecarWire.CHAT -> Chat
            }
    }
}
