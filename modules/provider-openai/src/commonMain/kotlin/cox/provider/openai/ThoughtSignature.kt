package cox.provider.openai

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

// Where Gemini puts a tool call's thought signature on the Chat wire. The page that documented the path became a
// "moved" notice and the path is not checked against a recorded live response yet, so both directions of it live
// here and nowhere else. The value is opaque: read as a string, never parsed, sent back unchanged.

internal const val EXTRA_CONTENT = "extra_content"
private const val VENDOR = "google"
private const val FIELD = "thought_signature"

/** The signature a streamed tool-call chunk carries, if any. */
internal fun thoughtSignature(chunk: JsonObject): String? =
    chunk[EXTRA_CONTENT]
        .obj()
        ?.get(VENDOR)
        .obj()
        ?.string(FIELD)

/** A tool call's `extra_content` carrying [signature] back to the server that produced it. */
internal fun signatureExtra(signature: String): JsonElement =
    buildJsonObject {
        putJsonObject(VENDOR) { put(FIELD, signature) }
    }
