package cox.provider.sidecar

import cox.protocol.CoxJson
import cox.protocol.ProviderError
import cox.protocol.ProviderEvent
import cox.protocol.ProviderSection
import cox.protocol.Request
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

// The wire between cox and the provider sidecar. Both ends compile these declarations, so a shape cannot drift
// between them; the payloads are `:protocol`'s own types in their usual JSON form.

/** Method names and the protocol version. */
public object SidecarProtocol {
    /** Bumped when a method or a shape changes incompatibly; both ends must agree. */
    public const val VERSION: Int = 1

    public const val INITIALIZE: String = "initialize"
    public const val OPEN: String = "provider/open"
    public const val STREAM: String = "provider/stream"

    /** A notification: one event of a call in flight. */
    public const val EVENT: String = "provider/event"

    /** The notification that withdraws a request, as ACP spells it. */
    public const val CANCEL: String = "\$/cancel_request"

    /** How both ends write and read the payloads. */
    public val json: Json = CoxJson
}

/** The vendor wire a section speaks. */
@Serializable
public enum class SidecarWire {
    /** Anthropic Messages, and LM Studio's `/v1/messages`. */
    @SerialName("anthropic")
    ANTHROPIC,

    /** OpenAI Responses. */
    @SerialName("responses")
    RESPONSES,

    /** OpenAI Chat Completions and the servers compatible with it. */
    @SerialName("chat")
    CHAT,
}

/** What cox asks for first. */
@Serializable
public data class InitializeParams(
    public val protocol: Int,
)

/** What the sidecar answers to [InitializeParams]. */
@Serializable
public data class InitializeResult(
    public val protocol: Int,
    /** The Koog version the sidecar was built with. */
    public val koog: String,
)

/** Opens one provider section: its wire, its settings and its key. */
@Serializable
public data class OpenParams(
    public val wire: SidecarWire,
    public val section: ProviderSection,
    /** The resolved key; `null` sends none. Travels over the pipe only, never on a command line or in a log. */
    public val apiKey: String? = null,
) {
    // A data class would print the key with everything else.
    override fun toString(): String = "OpenParams(wire=$wire, baseUrl=${section.baseUrl}, key=${apiKey?.let { "***" }})"
}

/** The sidecar's name for an opened section. */
@Serializable
public data class OpenResult(
    public val handle: String,
)

/** One call on an opened section; its events arrive as [EventParams] notifications tagged with [stream]. */
@Serializable
public data class StreamParams(
    public val handle: String,
    public val stream: String,
    public val request: Request,
)

/** How a call ended: [error] is `null` when it completed. */
@Serializable
public data class StreamResult(
    public val error: ProviderError? = null,
)

/** One event of the call [stream]. */
@Serializable
public data class EventParams(
    public val stream: String,
    public val event: ProviderEvent,
)
