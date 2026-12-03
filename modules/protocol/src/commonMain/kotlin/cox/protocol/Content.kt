package cox.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/** One block of the system prompt, with its own cache eligibility. */
@Serializable
public data class SystemBlock(
    /** The block's text. */
    public val text: String,
    /** Whether this block may sit before a cache breakpoint. */
    public val cache: Boolean,
)

/** Who sent a [Message] in a [Request]. */
@Serializable
public enum class Role {
    /** The end user; also carries tool results, by provider convention. */
    @SerialName("user")
    USER,

    /** The model. */
    @SerialName("assistant")
    ASSISTANT,
}

/** One piece of a [Message]'s content. */
@Serializable
public sealed interface Content {
    /** Plain text. */
    @Serializable
    @SerialName("text")
    public data class Text(
        /** The text. */
        public val text: String,
    ) : Content

    /** An extended-thinking block, replayed to providers that require it verbatim. */
    @Serializable
    @SerialName("thinking")
    public data class Thinking(
        /** The thinking text. */
        public val text: String,
        /** The provider's signature for this block, if it requires one. */
        public val signature: String? = null,
    ) : Content

    /** The model's request to use a tool. */
    @Serializable
    @SerialName("tool_use")
    public data class ToolUse(
        /** The call's id. */
        public val id: CallId,
        /** The tool name. */
        public val name: String,
        /** The (possibly still-accumulating) input. */
        public val input: JsonElement,
    ) : Content

    /** A tool's result, sent back to the model. */
    @Serializable
    @SerialName("tool_result")
    public data class ToolResult(
        /** Which call this answers. */
        @SerialName("call_id") public val callId: CallId,
        /** The result content, already truncated and sanitised for the model. */
        public val content: String,
        /** Whether the tool call failed. */
        @SerialName("is_error") public val isError: Boolean,
    ) : Content

    /** An inline image. */
    @Serializable
    @SerialName("image")
    public data class Image(
        /** MIME type. */
        @SerialName("media_type") public val mediaType: String,
        /** Base64-encoded bytes. */
        @SerialName("data_b64") public val dataB64: String,
    ) : Content

    /** A reference to archived content instead of the content itself (microcompaction). */
    @Serializable
    @SerialName("pointer")
    public data class Pointer(
        /** Where the full content lives. */
        public val archive: ArchiveRef,
        /** A short description shown in its place. */
        public val summary: String,
    ) : Content
}

/** One message in a [Request]. */
@Serializable
public data class Message(
    /** Who sent it. */
    public val role: Role,
    /** Its content blocks. */
    public val content: List<Content>,
)

/**
 * A provider-neutral request. Providers translate it to their own wire format; nothing above the provider layer
 * knows what that format is.
 */
@Serializable
public data class Request(
    /** The routing tier this request was assembled for. */
    public val tier: Tier,
    /** The job this request serves. */
    public val job: Job,
    /** The specific model to call. */
    public val model: ModelId,
    /** System prompt blocks, in cache-stable order. */
    public val system: List<SystemBlock>,
    /** Available tool specs, already filtered: deferred tools are absent unless discovered. */
    public val tools: List<ToolSpec>,
    /** The conversation so far. */
    public val messages: List<Message>,
    /** Requested reasoning effort. */
    public val effort: Effort,
    /** Max output tokens. */
    @SerialName("max_tokens") public val maxTokens: Int,
    /** Extended-thinking mode. */
    public val thinking: Thinking,
    /** Indices into `system` + `messages`, in that concatenated order, marking cache breakpoints; at most 3. */
    @SerialName("cache_breakpoints") public val cacheBreakpoints: List<Int>,
    /** Sequences that stop generation. */
    @SerialName("stop_sequences") public val stopSequences: List<String>,
)

/** One event from a provider's streamed response. */
@Serializable
public sealed interface ProviderEvent {
    /** The stream started; names the model that answered, which may differ from the requested alias. */
    @Serializable
    @SerialName("message_start")
    public data class MessageStart(
        /** The model that is responding. */
        public val model: ModelId,
    ) : ProviderEvent

    /** The next chunk of assistant text. */
    @Serializable
    @SerialName("text_delta")
    public data class TextDelta(
        /** The text chunk. */
        public val text: String,
    ) : ProviderEvent

    /** The next chunk of thinking text. */
    @Serializable
    @SerialName("thinking_delta")
    public data class ThinkingDelta(
        /** The text chunk. */
        public val text: String,
    ) : ProviderEvent

    /** A tool-use block started. */
    @Serializable
    @SerialName("tool_use_start")
    public data class ToolUseStart(
        /** The call's id. */
        public val id: CallId,
        /** The tool name. */
        public val name: String,
    ) : ProviderEvent

    /**
     * The current tool-use block's thought signature. Opaque: it is never read, and replayed only to the wire
     * that produced it. Follows its call's start, before the end.
     */
    @Serializable
    @SerialName("tool_use_signature")
    public data class ToolUseSignature(
        /** The signature, byte-for-byte as received. */
        public val signature: String,
    ) : ProviderEvent

    /** The next chunk of a tool-use block's JSON input. */
    @Serializable
    @SerialName("tool_use_input_delta")
    public data class ToolUseInputDelta(
        /** The raw JSON chunk; accumulate and parse once the block ends. */
        public val text: String,
    ) : ProviderEvent

    /** The current tool-use block finished. */
    @Serializable
    @SerialName("tool_use_end")
    public data object ToolUseEnd : ProviderEvent

    /** The stream stopped. */
    @Serializable
    @SerialName("stop")
    public data class Stop(
        /** Why it stopped. */
        public val stop: StopReason,
    ) : ProviderEvent

    /** Final usage for this call. */
    @Serializable
    @SerialName("usage")
    public data class Usage(
        /** The recorded usage. */
        public val usage: cox.protocol.Usage,
    ) : ProviderEvent

    /** The provider is retrying after a transient failure. */
    @Serializable
    @SerialName("retrying")
    public data class Retrying(
        /** Which retry attempt this is, from 1. */
        public val attempt: Int,
        /** How long the caller waited before this attempt. */
        @SerialName("after_ms") public val afterMs: Long,
    ) : ProviderEvent

    /** The call failed. */
    @Serializable
    @SerialName("error")
    public data class Error(
        /** The failure. */
        public val error: ProviderError,
    ) : ProviderEvent
}

/** What a provider implementation can do; used to skip unsupported request shapes instead of failing on them. */
@Serializable
public data class Caps(
    /** Supports prompt caching. */
    public val cache: Boolean,
    /** Supports extended or adaptive thinking. */
    public val thinking: Boolean,
    /** Supports first-party server tools such as web search passthrough. */
    @SerialName("server_tools") public val serverTools: Boolean,
    /** Supports a dedicated token-counting endpoint. */
    @SerialName("count_tokens") public val countTokens: Boolean,
    /** The model's max context window, in tokens. */
    @SerialName("max_context") public val maxContext: Int,
)

/**
 * Which provider backend is in play; matches the provider config sections.
 *
 * On the wire it is one string: a fixed name, or `plugin:<section>` for a plugin-defined section, the same shape
 * as [Job.Plugin].
 */
@Serializable(with = ProviderIdSerializer::class)
public sealed interface ProviderId {
    /** Anthropic Messages API. */
    public data object Anthropic : ProviderId

    /** OpenAI Responses or Chat Completions API. */
    public data object OpenAi : ProviderId

    /** A local OpenAI-compatible server. */
    public data object Local : ProviderId

    /** The Jev decision-model API. */
    public data object Jev : ProviderId

    /** An external CLI agent from a plugin, billed on the user's own plan, so its ledger rows cost nothing. */
    public data object External : ProviderId

    /** A plugin-defined provider section. */
    public data class Plugin(
        public val section: String,
    ) : ProviderId
}

private val PROVIDER_TAGS: List<Pair<String, ProviderId>> =
    listOf(
        "anthropic" to ProviderId.Anthropic,
        "openai" to ProviderId.OpenAi,
        "local" to ProviderId.Local,
        "jev" to ProviderId.Jev,
        "external" to ProviderId.External,
    )

internal object ProviderIdSerializer : PluginTagSerializer<ProviderId>(
    serialName = "cox.protocol.ProviderId",
    fixed = PROVIDER_TAGS,
    plugin = { ProviderId.Plugin(it) },
    pluginIdOf = { (it as? ProviderId.Plugin)?.section },
)
