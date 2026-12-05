package cox.pluginhost

import cox.pluginapi.AbiJson
import cox.pluginapi.NoticeLevel
import cox.sanitize.sanitize
import cox.sanitize.scrub
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/** Plugin text leaving the host: escapes stripped, then secret shapes redacted. */
internal fun clean(text: String): String = scrub(sanitize(text))

/** A plugin can never raise `budget` or `security`: anything but `info` is `warn`. */
internal fun cap(level: JsonElement): NoticeLevel =
    try {
        AbiJson.decodeFromJsonElement(NoticeLevel.serializer(), level)
    } catch (_: SerializationException) {
        NoticeLevel.Warn
    } catch (_: IllegalArgumentException) {
        NoticeLevel.Warn
    }

/**
 * [value] with every object's keys in byte order, at every depth. The archive answered every host call with a
 * `serde_json::Value`, whose objects are ordered maps, so this is the order its replies and its stored kv values had.
 */
internal fun sortedKeys(value: JsonElement): JsonElement =
    when (value) {
        is JsonObject -> JsonObject(value.entries.sortedWith(KEY_ORDER).associate { it.key to sortedKeys(it.value) })
        is JsonArray -> JsonArray(value.map(::sortedKeys))
        is JsonPrimitive -> value
    }

/** Every string in [value] redacted on its own, so a replacement never cuts through the JSON around it. */
internal fun redacted(value: JsonElement): JsonElement =
    when (value) {
        is JsonObject -> JsonObject(value.mapValues { redacted(it.value) })
        is JsonArray -> JsonArray(value.map(::redacted))
        is JsonPrimitive -> if (value.isString) JsonPrimitive(scrub(value.content)) else value
    }

// Rust compares `String`s by their UTF-8 bytes, which orders as code points do, not as UTF-16 units.
private val KEY_ORDER: Comparator<Map.Entry<String, JsonElement>> =
    Comparator { left, right -> compareCodePoints(left.key, right.key) }

private fun compareCodePoints(
    left: String,
    right: String,
): Int {
    val a = left.encodeToByteArray()
    val b = right.encodeToByteArray()
    for (index in 0 until minOf(a.size, b.size)) {
        val order = a[index].toUByte().compareTo(b[index].toUByte())
        if (order != 0) return order
    }
    return a.size.compareTo(b.size)
}

/**
 * State the worker and the session's other threads share. Each change builds a new value and swaps it in, so a
 * reader never sees half of one.
 */
@OptIn(ExperimentalAtomicApi::class)
internal class Shared<T>(
    initial: T,
) {
    private val state = AtomicReference(initial)

    val value: T get() = state.load()

    /** Applies [change] to the current value until no other thread changed it meanwhile; returns its answer. */
    fun <R> modify(change: (T) -> Pair<T, R>): R {
        while (true) {
            val before = state.load()
            val (after, answer) = change(before)
            if (state.compareAndSet(before, after)) return answer
        }
    }
}
