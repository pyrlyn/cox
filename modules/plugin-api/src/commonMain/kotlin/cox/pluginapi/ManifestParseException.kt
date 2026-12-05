package cox.pluginapi

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/** A `plugin.toml` that is not a manifest: a missing or unknown key, a value of the wrong type or an unknown name. */
public class ManifestParseException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

// Unknown keys stay an error here, unlike the ABI payloads: the manifest is ours, and a misspelt capability must not
// silently grant less or more than the author meant.
private val manifestJson = Json { encodeDefaults = true }

/** The manifest [tree] describes, without [validate]-ing it. Every key must be one the manifest knows. */
public fun parseManifest(tree: JsonElement): PluginManifest =
    try {
        manifestJson.decodeFromJsonElement(PluginManifest.serializer(), tree)
    } catch (e: IllegalArgumentException) {
        // kotlinx raises its own exception for a bad tree, and `require` calls inside the decoders raise this one.
        throw ManifestParseException(e.message ?: "not a plugin manifest", e)
    }
