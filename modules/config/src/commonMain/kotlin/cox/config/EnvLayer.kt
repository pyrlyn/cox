package cox.config

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private const val PREFIX = "COX_"

/**
 * `COX_*` variables that are not config keys: the test-double provider selectors, the home folder (applied to
 * `core.home` on its own), the backend a sandbox test pins (set across CI), the plain surface's own switches, the
 * keyring switch and the cloud-agent test URL. Matched against the name after the prefix, lower-cased.
 */
private val NOT_KEYS =
    setOf(
        "home",
        "provider",
        "scenario",
        "cassettes",
        "expect_sandbox",
        "plain",
        "ax_startup_quiet_ms",
        "keyring",
        "cursor_cloud_url",
    )

/** The `COX_*` variables of [environment] as one layer, keys resolved against [keys] (the defaults tree). */
internal fun envLayer(
    environment: Map<String, String>,
    keys: JsonObject,
): JsonObject {
    var layer = JsonObject(emptyMap())
    environment.forEach { (name, value) ->
        val rest = name.takeIf { it.startsWith(PREFIX) }?.removePrefix(PREFIX)?.lowercase() ?: return@forEach
        if (rest.isEmpty() || rest in NOT_KEYS) return@forEach
        layer = layer.with(dotted(envKey(keys, rest)), envValue(value))
    }
    environment["COX_HOME"]?.let { layer = layer.with(listOf("core", "home"), JsonPrimitive(it)) }
    return layer
}

/**
 * The dotted key a variable name (prefix gone, lower case) stands for. Splitting on every `_` would turn
 * `tui_show_thinking` into `tui.show.thinking`, so each level takes the longest known name that is the whole rest
 * or a prefix of it followed by `_`. Whatever no known name covers (a typo, an entry of an open table) is split on
 * `_`, so it still lands somewhere the schema check can name.
 */
internal fun envKey(
    keys: JsonObject,
    name: String,
): String {
    var rest = name
    var table: JsonObject? = keys
    val parts = mutableListOf<String>()
    while (table != null) {
        val hit =
            table.keys
                .filter { rest.startsWith(it) && (rest.length == it.length || rest[it.length] == '_') }
                .maxByOrNull { it.length } ?: break
        parts += hit
        rest = rest.removePrefix(hit).removePrefix("_")
        table = table[hit] as? JsonObject
    }
    if (rest.isNotEmpty()) parts += rest.split('_')
    return parts.joinToString(".")
}

/** A variable's text as a value: a boolean, a number or a bracketed list read as such, anything else a string. */
internal fun envValue(text: String): JsonElement {
    val trimmed = text.trim()
    return when {
        trimmed == "true" || trimmed == "false" -> JsonPrimitive(trimmed.toBooleanStrict())
        trimmed.toLongOrNull() != null -> JsonPrimitive(trimmed.toLong())
        trimmed.toDoubleOrNull() != null && trimmed.any(Char::isDigit) -> JsonPrimitive(trimmed.toDouble())
        trimmed.startsWith('[') && trimmed.endsWith(']') -> list(trimmed.substring(1, trimmed.length - 1))
        else -> JsonPrimitive(text)
    }
}

private fun list(inner: String): JsonArray =
    JsonArray(
        inner
            .split(',')
            .map { it.trim().removeSurrounding("\"") }
            .filter { it.isNotEmpty() }
            .map(::envValue),
    )
