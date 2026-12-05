package cox.ext

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * Headers written as flow YAML, which is JSON, read without the native YAML reader, so the common tests run on the
 * JVM too. The block-YAML fixtures are read by the native tests through [KitHeaders]-backed readers.
 */
internal object JsonHeaders : HeaderReader {
    override fun read(yaml: String): JsonObject =
        try {
            if (yaml.isBlank()) JsonObject(emptyMap()) else Json.parseToJsonElement(yaml) as JsonObject
        } catch (e: SerializationException) {
            throw ExtException("frontmatter: ${e.message.orEmpty().lines().first()}", e)
        } catch (e: ClassCastException) {
            throw ExtException("frontmatter: expected a mapping", e)
        }
}
