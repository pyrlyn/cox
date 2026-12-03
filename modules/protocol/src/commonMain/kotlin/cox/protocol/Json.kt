package cox.protocol

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json

/**
 * The one JSON configuration for the wire contract.
 *
 * `encodeDefaults` is on because serde writes every field, `None` included, as `null`; the few fields serde
 * omits are marked `EncodeDefault.Mode.NEVER` where they are declared. `ignoreUnknownKeys` is on because serde
 * ignores unknown fields unless told otherwise, and an older reader must survive a newer rollout line. The class
 * discriminator stays `type`, the tag serde writes.
 */
public val CoxJson: Json =
    Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

private const val PLUGIN_PREFIX = "plugin:"

/**
 * Serializer for a type that is a plain string on the wire: one of a fixed set of tags, or `plugin:<id>`.
 * An unknown tag and an empty plugin id are both errors, as in the serde implementation it mirrors.
 */
internal abstract class PluginTagSerializer<T : Any>(
    serialName: String,
    private val fixed: List<Pair<String, T>>,
    private val plugin: (String) -> T,
    private val pluginIdOf: (T) -> String?,
) : KSerializer<T> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor(serialName, PrimitiveKind.STRING)

    override fun serialize(
        encoder: Encoder,
        value: T,
    ) {
        val tag = fixed.firstOrNull { it.second == value }?.first ?: (PLUGIN_PREFIX + pluginIdOf(value))
        encoder.encodeString(tag)
    }

    override fun deserialize(decoder: Decoder): T {
        val text = decoder.decodeString()
        return fixed.firstOrNull { it.first == text }?.second
            ?: text
                .takeIf { it.startsWith(PLUGIN_PREFIX) }
                ?.removePrefix(PLUGIN_PREFIX)
                ?.takeIf { it.isNotEmpty() }
                ?.let(plugin)
            ?: throw SerializationException("unknown variant `$text` for ${descriptor.serialName}")
    }
}
