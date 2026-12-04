package cox.config

import fs.FsException
import fs.WriteOptions
import kotlinx.io.files.Path
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import platform.posix.sched_yield
import toml.TomlException
import toml.TomlParser
import tomlaot.TomlAotException
import tomlaot.TomlDoc
import tomlaot.TomlValue
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi

// Edits to the user's config file. Every line the edit does not touch, comments included, is written back as it
// was, and the result must load before it replaces the file, so a refused value never reaches the disk.

private const val PROBE = "v"

/**
 * `cox config set <key> <value>` on the file at [path], created with its folders when absent. [raw] is read as a
 * TOML value (`5`, `true`, `"text"`, `[1, 2]`) and as a bare string when it is not one, so `sonnet` needs no quotes.
 *
 * @throws ConfigException when the file is not TOML, the key cannot be set there, or the value is refused.
 */
public fun setConfigValue(
    path: Path,
    key: String,
    raw: String,
): Unit = oneAtATime { setLocked(path, key, raw) }

private fun setLocked(
    path: Path,
    key: String,
    raw: String,
) {
    val parts = dotted(key)
    if (parts.any { it.isEmpty() }) throw ConfigException(key, "not a config key")
    val existing = readTextOrNull(path).orEmpty()
    // `toml-aot` edits text it does not validate, so a broken file is refused before it is touched.
    parseToml(existing, path.toString())
    val doc = TomlDoc.parse(existing)
    editing(key) {
        val table = if (parts.size == 1) doc.root else doc.ensureTable(parts.dropLast(1).joinToString("."))
        table[parts.last()] = parseValue(raw)
    }
    replace(path, doc.toString())
}

// kotlinx-io's `Path.parent` calls Apple's `dirname`, which shares one buffer between threads
// (https://github.com/Kotlin/kotlinx-io/issues/559, open in 0.9.3), and the kit's file calls go through it. Two
// edits at once in one process could open a wrong path, so they take turns; the file lock still orders processes.
@OptIn(ExperimentalAtomicApi::class)
internal val busy = AtomicBoolean(false)

@OptIn(ExperimentalAtomicApi::class)
internal inline fun <T> oneAtATime(edit: () -> T): T {
    while (!busy.compareAndSet(expectedValue = false, newValue = true)) sched_yield()
    try {
        return edit()
    } finally {
        busy.store(false)
    }
}

/** [raw] as the value `cox config set` writes: TOML when it parses as one value, a string otherwise. */
internal fun parseValue(raw: String): TomlValue {
    val text = raw.trim()
    val value =
        try {
            TomlParser.parse("$PROBE = $text").takeIf { it.size == 1 }?.get(PROBE)
        } catch (_: TomlException) {
            // Not TOML on its own, such as a model name typed without quotes: the words are the value.
            null
        }
    return when {
        value == null -> TomlValue.Str(raw)
        value is JsonPrimitive && value.isString && text.first() in "\"'" -> TomlValue.Str(value.content)
        value is JsonPrimitive && value.booleanOrNull != null -> TomlValue.Bool(value.booleanOrNull == true)
        value is JsonPrimitive && Schema.isInteger(value) -> TomlValue.Int(value.content.toLong())
        else -> TomlValue.Raw(text)
    }
}

internal fun replace(
    path: Path,
    contents: String,
) {
    checkUserLayer(parseToml(contents, path.toString()))
    writing(path) { WriteOptions(createParent = true).write(path, contents.encodeToByteArray()) }
}

internal inline fun editing(
    key: String,
    edit: () -> Unit,
) {
    try {
        edit()
    } catch (e: TomlAotException) {
        throw ConfigException(key, e.message ?: "cannot be set in this file", e)
    }
}

internal inline fun <T> writing(
    path: Path,
    write: () -> T,
): T =
    try {
        write()
    } catch (e: FsException) {
        throw ConfigException("", "could not write $path: ${e.message}", e)
    }
