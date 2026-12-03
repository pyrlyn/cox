package cox.provider.anthropic

import cox.models.Api
import cox.models.Capabilities
import cox.models.effortFor
import cox.models.supportsAdaptiveThinking
import cox.protocol.ModelId
import cox.protocol.Request
import cox.protocol.Role
import cox.protocol.Thinking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * The pure translation of a [Request] into the body of `POST /v1/messages`. No I/O and no client state, so every
 * rule that decides cost (where `cache_control` lands, whether a thinking block is replayed, which effort is asked
 * for) is tested against a recorded body instead of a live call.
 */
public object AnthropicRequest {
    /**
     * Anthropic takes at most four `cache_control` breakpoints; a fifth is a 400. Context assembly plans for three
     * and the body is clamped here, so a caller's mistake costs a cache miss, not the turn.
     */
    public const val MAX_BREAKPOINTS: Int = 4

    /** What the body needs from the provider beyond the [Request] itself. */
    public data class Config(
        /** The TTL written into every `cache_control` block. */
        public val ttl: CacheTtl = CacheTtl.FIVE_MINUTES,
        /** Ask for `fallbacks: "default"`; the matching beta header must go with it. */
        public val fallbacks: Boolean = false,
        /**
         * The model that produced the thinking blocks in history. [Content][cox.protocol.Content] does not record
         * it, so the caller, which saw the model switch, says it here. `null`, or a model other than the request's,
         * drops the blocks.
         */
        public val thinkingModel: ModelId? = null,
    )

    /** The JSON body for [request], its keys in the order cox has always sent them. */
    public fun body(
        request: Request,
        config: Config,
    ): JsonObject {
        // The name rule, not a catalog row, says whether a model takes adaptive thinking.
        val caps = Capabilities(adaptiveThinking = supportsAdaptiveThinking(request.model.value))
        val sent = effortFor(Api.ANTHROPIC, request.effort, caps)
        val contents = request.messages.map { it.blocks(request.model, config.thinkingModel) }
        val marks = Breakpoints.place(request, contents.map { it.size })
        val cache = cacheControl(config.ttl)
        return buildJsonObject {
            put("model", request.model.value)
            put("max_tokens", request.maxTokens)
            put("messages", messages(request, contents, marks.messages, cache))
            put("stream", true)
            sent?.let { putJsonObject("output_config") { put("effort", it.effort.wireName) } }
            if (request.system.isNotEmpty()) put("system", system(request, marks.system, cache))
            if (request.tools.isNotEmpty()) {
                put("tools", tools(request))
                // Never `any` or `tool`: forced tool use is a 400 on some tiers, and cox sends every model the same
                // request shape.
                putJsonObject("tool_choice") { put("type", "auto") }
            }
            if (request.thinking == Thinking.ADAPTIVE && sent?.adaptiveThinking == true) {
                putJsonObject("thinking") { put("type", "adaptive") }
            }
            if (request.stopSequences.isNotEmpty()) {
                put("stop_sequences", JsonArray(request.stopSequences.map(::JsonPrimitive)))
            }
            // The scalar form: Anthropic picks the substitute by refusal category, so no model list goes stale.
            if (config.fallbacks) put("fallbacks", "default")
        }
    }

    private fun cacheControl(ttl: CacheTtl): JsonObject =
        buildJsonObject {
            put("type", "ephemeral")
            put("ttl", ttl.wire)
        }

    private fun messages(
        request: Request,
        contents: List<List<JsonObject>>,
        marked: Set<Int>,
        cache: JsonObject,
    ): JsonArray =
        JsonArray(
            request.messages.mapIndexed { index, message ->
                val blocks = contents[index]
                buildJsonObject {
                    put("role", if (message.role == Role.USER) "user" else "assistant")
                    // A message breakpoint marks the last block, whatever its kind: Anthropic caches the prefix up
                    // to and including the marked block.
                    val withMark = if (index in marked) blocks.dropLast(1) + blocks.last().cached(cache) else blocks
                    put("content", JsonArray(withMark))
                }
            },
        )

    private fun system(
        request: Request,
        marked: Set<Int>,
        cache: JsonObject,
    ): JsonArray =
        JsonArray(
            request.system.mapIndexed { index, block ->
                val text = textBlock(block.text)
                if (index in marked) text.cached(cache) else text
            },
        )

    private fun tools(request: Request): JsonArray =
        JsonArray(
            request.tools.map {
                buildJsonObject {
                    put("name", it.name)
                    put("description", it.description)
                    // Caller data, forwarded as is: a schema keyword cox does not know still reaches the model.
                    put("input_schema", it.inputSchema)
                }
            },
        )

    // The key goes last in the block, where cox has always put it.
    private fun JsonObject.cached(cache: JsonObject): JsonObject = JsonObject(this + ("cache_control" to cache))
}
