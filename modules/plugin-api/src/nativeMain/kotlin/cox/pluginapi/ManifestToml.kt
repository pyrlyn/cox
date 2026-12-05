package cox.pluginapi

import toml.TomlException
import toml.TomlParser

/**
 * The manifest in [text], the contents of a `plugin.toml`, without [validate]-ing it.
 *
 * @throws ManifestParseException when the text is not TOML or not a manifest.
 */
public fun parseManifestToml(text: String): PluginManifest {
    val tree =
        try {
            TomlParser.parse(text)
        } catch (e: TomlException) {
            throw ManifestParseException("plugin.toml is not valid TOML: ${e.message}", e)
        }
    return parseManifest(tree)
}
