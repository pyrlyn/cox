package cox.app

import cox.protocol.CoxJson
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** One variant of an adjacently tagged enum: its tag, how to tell it apart, and its content both ways. */
internal class Variant<T : Any>(
    val tag: String,
    val matches: (T) -> Boolean,
    /** The content, or null for a unit variant, which serde writes as the tag alone. */
    val content: (T) -> JsonElement?,
    val read: (JsonElement?) -> T,
)

/** A unit variant: `{"<tag key>":"<tag>"}`. */
internal fun <T : Any> unit(
    tag: String,
    value: T,
): Variant<T> = Variant(tag, { it == value }, { null }, { value })

/** A struct variant: its fields are the content object. */
internal inline fun <T : Any, reified V : T> struct(
    tag: String,
    serializer: KSerializer<V>,
): Variant<T> =
    Variant(
        tag,
        { it is V },
        { CoxJson.encodeToJsonElement(serializer, it as V) },
        { CoxJson.decodeFromJsonElement(serializer, present(tag, it)) },
    )

/** A newtype variant: the one value it wraps is the content. */
internal inline fun <T : Any, reified V : T, I> newtype(
    tag: String,
    inner: KSerializer<I>,
    crossinline wrap: (I) -> V,
    crossinline unwrap: (V) -> I,
): Variant<T> =
    Variant(
        tag,
        { it is V },
        { CoxJson.encodeToJsonElement(inner, unwrap(it as V)) },
        { wrap(CoxJson.decodeFromJsonElement(inner, present(tag, it))) },
    )

/** A struct or newtype variant's content, which serde requires. */
internal fun present(
    tag: String,
    content: JsonElement?,
): JsonElement = content ?: throw SerializationException("variant `$tag` has no content")

/**
 * serde's adjacently tagged enum (`#[serde(tag = "…", content = "…")]`), which kotlinx.serialization has no mode for:
 * the tag under [tagKey], the content under [contentKey], and no content for a unit variant. JSON only.
 */
internal open class Adjacent<T : Any>(
    name: String,
    private val tagKey: String,
    private val contentKey: String,
    private val variants: List<Variant<T>>,
) : KSerializer<T> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor(name)

    /** Every tag, for the check that no message is named after a secret. */
    val tags: List<String> get() = variants.map { it.tag }

    override fun serialize(
        encoder: Encoder,
        value: T,
    ) {
        val json = encoder as? JsonEncoder ?: throw SerializationException("$tagKey-tagged values are JSON only")
        val variant = variants.first { it.matches(value) }
        val fields = linkedMapOf<String, JsonElement>(tagKey to JsonPrimitive(variant.tag))
        variant.content(value)?.let { fields[contentKey] = it }
        json.encodeJsonElement(JsonObject(fields))
    }

    override fun deserialize(decoder: Decoder): T {
        val json = decoder as? JsonDecoder ?: throw SerializationException("$tagKey-tagged values are JSON only")
        val fields = json.decodeJsonElement() as? JsonObject ?: throw SerializationException("expected an object")
        val tag = (fields[tagKey] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        val variant =
            variants.firstOrNull { it.tag == tag }
                ?: throw SerializationException("unknown variant `$tag` of `$tagKey`")
        return variant.read(fields[contentKey])
    }
}
