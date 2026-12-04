package cox.tui

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * What [KeymapLoader.load] built and what it could not use: [warnings] are for the user (their own file), [skipped]
 * for the debug log (Claude's entries cox has no action for, chords).
 */
public data class LoadedKeymap(
    val keymap: Keymap,
    val warnings: List<String>,
    val skipped: List<String>,
)

/** Claude Code's keybindings as `(key, action)` pairs, and why a file was not read. */
public data class ClaudeKeybindings(
    val bindings: List<Pair<String, String>>,
    val notices: List<String>,
)

/** Builds the live keymap from the user's files. The callers read the files, so tests never touch a home. */
public object KeymapLoader {
    /**
     * The defaults, then Claude Code's `(key, action)` pairs added for the actions both have, then
     * `keybindings.toml` ([toml], the file's tree, or why it could not be read) rebinding on top: cox's own file
     * wins. The kit's TOML reader is native, so the caller parses the file.
     */
    public fun load(
        toml: Result<JsonObject>?,
        claude: List<Pair<String, String>>,
    ): LoadedKeymap {
        val keymap = Keymap.default()
        val skipped =
            claude.mapNotNull { (key, name) ->
                val action =
                    KeyAction.fromClaude(name) ?: return@mapNotNull "claude keybinding $name on $key: no cox action"
                keymap.put(action, key)?.let { "claude keybinding $it" }
            }
        val warnings = toml?.let { rebind(keymap, it) }.orEmpty()
        return LoadedKeymap(keymap, warnings, skipped)
    }

    private fun rebind(
        keymap: Keymap,
        toml: Result<JsonObject>,
    ): List<String> {
        val root = toml.getOrElse { return listOf("keybindings.toml skipped: ${it.message}") }
        return flatten(root, "").mapNotNull { (id, value) ->
            val action = KeyAction.fromId(id) ?: return@mapNotNull "keybindings.toml: unknown action \"$id\""
            val keys = keysOf(value) ?: return@mapNotNull "keybindings.toml: $id: a key or a list of keys"
            keymap.rebind(action, keys)?.let { "keybindings.toml: $it" }
        }
    }

    private fun keysOf(value: JsonElement): List<String>? =
        when (value) {
            is JsonPrimitive -> {
                if (value.isString) listOf(value.content) else null
            }

            is JsonArray -> {
                value
                    .map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
                    .takeIf { null !in it }
                    ?.filterNotNull()
            }

            is JsonObject -> {
                null
            }
        }

    /** `mode.cycle = "shift+tab"` is a dotted key, so TOML nests it; the table path joined by `.` is the id again. */
    private fun flatten(
        node: JsonObject,
        prefix: String,
    ): List<Pair<String, JsonElement>> =
        node.flatMap { (key, child) ->
            val id = if (prefix.isEmpty()) key else "$prefix.$key"
            if (child is JsonObject) flatten(child, id) else listOf(id to child)
        }

    /**
     * Claude Code's `keybindings.json` ([text], read from [path]), every context block flattened:
     * `{"bindings": [{"context": "Chat", "bindings": {"ctrl+s": "chat:submit"}}]}`. A `null` action unbinds one of
     * Claude's own defaults, which means nothing to cox, so it is dropped; a file of another shape is a notice.
     */
    public fun claudeKeybindings(
        text: String,
        path: String,
    ): ClaudeKeybindings =
        try {
            ClaudeKeybindings(claudePairs(Json.parseToJsonElement(text)), emptyList())
        } catch (e: IllegalArgumentException) {
            // kotlinx's SerializationException for text that is not JSON is one of these too.
            ClaudeKeybindings(emptyList(), listOf("claude keybindings $path skipped: ${e.message}"))
        }

    private fun claudePairs(root: JsonElement): List<Pair<String, String>> {
        val blocks = shaped<JsonObject>(root, "the file").let { it["bindings"] ?: JsonArray(emptyList()) }
        return shaped<JsonArray>(blocks, "bindings").flatMap { block ->
            val map = shaped<JsonObject>(block, "a context block")["bindings"] ?: JsonObject(emptyMap())
            shaped<JsonObject>(map, "a context's bindings").mapNotNull { (key, action) ->
                (action as? JsonPrimitive)?.takeIf { it.isString }?.let { key to it.content }
            }
        }
    }

    private inline fun <reified T : JsonElement> shaped(
        element: JsonElement,
        what: String,
    ): T = element as? T ?: throw IllegalArgumentException("$what is not a JSON ${T::class.simpleName}")
}
