package cox.store

import cox.protocol.CoxJson
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

/**
 * The text a ledger column holds for an enum-like protocol value: the string its serializer writes on the wire, so
 * the stored tags and the wire format cannot drift apart through a second mapping.
 */
internal fun <T> tag(
    serializer: KSerializer<T>,
    value: T,
): String = CoxJson.encodeToJsonElement(serializer, value).jsonPrimitive.content

/** [tag] backwards; `null` when the text no longer names a value: a damaged row, not one to default. */
internal fun <T> untag(
    serializer: KSerializer<T>,
    text: String,
): T? =
    try {
        CoxJson.decodeFromJsonElement(serializer, JsonPrimitive(text))
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
