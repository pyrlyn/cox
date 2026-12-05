package cox.pluginapi

import kotlinx.serialization.SerializationException
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder

// The ABI is JSON by definition, and a few shapes (an externally tagged widget, a flattened or untagged union) are
// not something the generated serializers can write, so those serializers work on JSON trees.

internal fun Encoder.asJson(): JsonEncoder =
    this as? JsonEncoder ?: throw SerializationException("plugin ABI payloads are JSON")

internal fun Decoder.asJson(): JsonDecoder =
    this as? JsonDecoder ?: throw SerializationException("plugin ABI payloads are JSON")

/**
 * The value [block] decodes, or `null` when the tree is not that shape: how serde's untagged enums try each variant.
 */
internal inline fun <T : Any> attempt(block: () -> T): T? =
    try {
        block()
    } catch (_: IllegalArgumentException) {
        // A SerializationException is one; so is the cast of a tree to the wrong kind of node.
        null
    }
