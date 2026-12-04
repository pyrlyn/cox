package cox.config

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

// A config layer is a JSON tree: tables are objects, everything else is a leaf. Keys are dotted paths.

internal fun dotted(key: String): List<String> = key.split('.')

/** The node at [path], or `null` when some table on the way does not have it. */
internal fun JsonObject.at(path: List<String>): JsonElement? {
    var node: JsonElement = this
    for (part in path) node = (node as? JsonObject)?.get(part) ?: return null
    return node
}

/** This tree with [value] at [path], creating the tables on the way; a `null` value removes the key. */
internal fun JsonObject.with(
    path: List<String>,
    value: JsonElement?,
): JsonObject {
    val head = path.first()
    val updated =
        if (path.size == 1) {
            value
        } else {
            ((this[head] as? JsonObject) ?: JsonObject(emptyMap())).with(path.drop(1), value)
        }
    return JsonObject(if (updated == null) this - head else this + (head to updated))
}

/** A layer from dotted keys and their values, such as the one the command-line flags make. */
public fun treeOf(values: Map<String, JsonElement>): JsonObject =
    values.entries.fold(JsonObject(emptyMap())) { tree, (key, value) -> tree.with(dotted(key), value) }

/** Every leaf under this tree with its dotted key, in the tree's own order. */
internal fun JsonObject.leaves(prefix: String = ""): List<Pair<String, JsonElement>> =
    entries.flatMap { (key, value) ->
        val path = if (prefix.isEmpty()) key else "$prefix.$key"
        if (value is JsonObject) value.leaves(path) else listOf(path to value)
    }

/**
 * [over] laid on [base] as figment's `merge` does: tables merge key by key, any other value replaces the one
 * below it whole, arrays included.
 */
internal fun merge(
    base: JsonObject,
    over: JsonObject,
): JsonObject =
    JsonObject(
        base +
            over.mapValues { (key, value) ->
                val below = base[key]
                if (below is JsonObject && value is JsonObject) merge(below, value) else value
            },
    )

/**
 * [over] joined to [base] as figment's `adjoin` does: a value already set wins, arrays are concatenated, and
 * [over] only fills keys [base] does not have. The Claude Code import adds rules and hooks this way and changes
 * nothing a `.cox` layer chose.
 */
internal fun adjoin(
    base: JsonObject,
    over: JsonObject,
): JsonObject =
    JsonObject(
        over +
            base.mapValues { (key, value) ->
                val added = over[key]
                when {
                    value is JsonObject && added is JsonObject -> adjoin(value, added)
                    value is JsonArray && added is JsonArray -> JsonArray(value + added)
                    else -> value
                }
            },
    )
