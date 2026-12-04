package cox.pluginapi

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

private const val REQUEST = "request"

/** `cox_provider_stream` input; the output is a list of provider events. */
@Serializable(with = ProviderCallSerializer::class)
public data class ProviderCall(
    /** The provider-neutral request. */
    val request: JsonElement,
    /** The model id to send. */
    val model: String,
    /**
     * The section's base URL as the host bound it, which a user config may override; `cox_http` allows only this
     * host. Absent from an older host, so a guest falls back to its manifest's `base_url`. Left out of the JSON
     * when absent, unlike every other optional field.
     */
    val baseUrl: String? = null,
)

@Serializable
private class ProviderCallWire(
    val request: JsonElement,
    val model: String,
    @SerialName("base_url") val baseUrl: String? = null,
)

internal object ProviderCallSerializer : KSerializer<ProviderCall> {
    private val wire = ProviderCallWire.serializer()

    override val descriptor: SerialDescriptor = wire.descriptor

    override fun serialize(
        encoder: Encoder,
        value: ProviderCall,
    ) {
        val written =
            encoder.asJson().json.encodeToJsonElement(
                wire,
                ProviderCallWire(value.request, value.model, value.baseUrl),
            )
        // The archive skipped this one field when it was `None`, so an older host's bytes did not change.
        val kept = if (value.baseUrl == null) JsonObject(written.jsonObject - "base_url") else written
        encoder.asJson().encodeJsonElement(kept)
    }

    override fun deserialize(decoder: Decoder): ProviderCall {
        val wired = decoder.asJson().json.decodeFromJsonElement(wire, decoder.asJson().decodeJsonElement())
        return ProviderCall(wired.request, wired.model, wired.baseUrl)
    }
}

/**
 * `cox_model_call` input, and what [DecideOut.Call] asks the host to run; the output is a list of provider events.
 * The target's fields sit beside `request`, so a tier call keeps the `{"tier": ...}` shape every older guest sends.
 */
@Serializable(with = ModelCallSerializer::class)
public data class ModelCall(
    /** Where the call goes. */
    val target: CallTarget,
    /** The request; the host sets its tier, model and job. */
    val request: JsonElement,
)

/** Where a [ModelCall] goes. Untagged on the wire: the target's one key says which. */
@Serializable(with = CallTargetSerializer::class)
public sealed interface CallTarget {
    /**
     * The router's pick for a tier; the host clamps it to the grant, never `think`. The only target
     * `cox_model_call` takes.
     */
    @Serializable
    public data class Tier(
        /** The tier to route at. */
        val tier: ModelTier,
    ) : CallTarget

    /**
     * One of the plugin's own `[[provider]]` sections, run by the host after `cox_decide` returns
     * ([DecideOut.Call]), never from inside an export: the plugin's one worker would be waiting on itself.
     */
    @Serializable
    public data class Own(
        /** The section and the model to send. */
        @SerialName("own_provider") val ownProvider: OwnProvider,
    ) : CallTarget
}

/** A plugin's own provider section and the model to ask it for. */
@Serializable
public data class OwnProvider(
    /** The `[[provider]]` section name. */
    val name: String,
    /** The model id to send. */
    val model: String,
)

internal object CallTargetSerializer : KSerializer<CallTarget> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("cox.pluginapi.CallTarget")

    override fun serialize(
        encoder: Encoder,
        value: CallTarget,
    ) = encoder.asJson().encodeJsonElement(targetObject(encoder.asJson(), value))

    override fun deserialize(decoder: Decoder): CallTarget =
        decodeTarget(decoder.asJson(), decoder.asJson().decodeJsonElement())
}

private fun targetObject(
    encoder: kotlinx.serialization.json.JsonEncoder,
    target: CallTarget,
): JsonObject =
    when (target) {
        is CallTarget.Tier -> encoder.json.encodeToJsonElement(CallTarget.Tier.serializer(), target)
        is CallTarget.Own -> encoder.json.encodeToJsonElement(CallTarget.Own.serializer(), target)
    }.jsonObject

private fun decodeTarget(
    decoder: kotlinx.serialization.json.JsonDecoder,
    element: JsonElement,
): CallTarget =
    attempt { decoder.json.decodeFromJsonElement(CallTarget.Tier.serializer(), element) }
        ?: attempt { decoder.json.decodeFromJsonElement(CallTarget.Own.serializer(), element) }
        ?: throw SerializationException("a model call needs a `tier` or an `own_provider`")

internal object ModelCallSerializer : KSerializer<ModelCall> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("cox.pluginapi.ModelCall")

    override fun serialize(
        encoder: Encoder,
        value: ModelCall,
    ) {
        val target = targetObject(encoder.asJson(), value.target)
        encoder.asJson().encodeJsonElement(JsonObject(target + (REQUEST to value.request)))
    }

    override fun deserialize(decoder: Decoder): ModelCall {
        val tree = decoder.asJson().decodeJsonElement().jsonObject
        val request = tree[REQUEST] ?: throw SerializationException("missing field `$REQUEST`")
        return ModelCall(decodeTarget(decoder.asJson(), JsonObject(tree - REQUEST)), request)
    }
}

/** `cox_http` input. */
@Serializable
public data class HttpReq(
    /** HTTP method. */
    val method: String,
    /** Full URL; its host must be allowed in this context. */
    val url: String,
    /** Request headers. */
    @Serializable(with = SortedStringMapSerializer::class) val headers: Map<String, String> = emptyMap(),
    /** UTF-8 body. */
    val body: String? = null,
)

/** `cox_http` output. */
@Serializable
public data class HttpResp(
    /** HTTP status. */
    val status: UShort,
    /** Response headers; repeated ones are joined with `, `. */
    @Serializable(with = SortedStringMapSerializer::class) val headers: Map<String, String> = emptyMap(),
    /** UTF-8 body, capped at the host's `max_http_response_bytes`. */
    val body: String = "",
)
