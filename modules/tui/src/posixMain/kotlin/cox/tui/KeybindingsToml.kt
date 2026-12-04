package cox.tui

import kotlinx.serialization.json.JsonObject
import toml.TomlException
import toml.TomlParser

/** `~/.cox/keybindings.toml` read for [KeymapLoader.load]: the tree, or why the text is not TOML. */
public fun keybindingsToml(text: String): Result<JsonObject> =
    try {
        Result.success(TomlParser.parse(text))
    } catch (e: TomlException) {
        Result.failure(e)
    }
