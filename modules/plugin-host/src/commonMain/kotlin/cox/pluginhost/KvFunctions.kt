package cox.pluginhost

import cox.pluginapi.AbiError
import cox.pluginapi.AbiJson
import cox.pluginapi.CapabilityLines
import cox.protocol.StoreError
import cox.protocol.StoreException
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull

/** `cox_kv_get`, `cox_kv_put` and `cox_kv_delete`: the plugin's own values, behind its `kv` grant and the quotas. */
internal object KvFunctions {
    /**
     * The longest key. Keys are not counted in the quota, so without a cap one key could hold what the quota exists
     * to stop.
     */
    const val MAX_KEY_BYTES: Int = 256

    val HANDLERS: List<Pair<HostImport, Handler>> =
        listOf(
            host("cox_kv_get") to ::get,
            host("cox_kv_put") to ::put,
            host("cox_kv_delete") to ::delete,
        )

    @Serializable
    private class KvPut(
        val key: String,
        val value: JsonElement,
    )

    private fun get(
        state: HostState,
        export: String,
        argument: JsonElement,
    ): JsonElement {
        val kv = kv(state, export)
        val key = key(parse(String.serializer(), argument))
        val bytes = stored { kv.kvGet(state.pluginId, key) } ?: return JsonNull
        return try {
            Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true))
        } catch (_: SerializationException) {
            failed(NOT_JSON)
        } catch (_: CharacterCodingException) {
            failed(NOT_JSON)
        }
    }

    private fun put(
        state: HostState,
        export: String,
        argument: JsonElement,
    ): JsonElement {
        val kv = kv(state, export)
        val put = parse(KvPut.serializer(), argument)
        // The bytes serde_json wrote for the archive's `Value`: compact, with every object's keys in order.
        val bytes = AbiJson.encodeToString(JsonElement.serializer(), sortedKeys(put.value)).encodeToByteArray()
        val limit = if (bytes.size > PluginKv.VALUE_LIMIT) PluginKv.VALUE_LIMIT else PluginKv.PLUGIN_LIMIT
        val key = key(put.key)
        try {
            kv.kvPut(state.pluginId, key, bytes)
        } catch (full: StoreException) {
            if (full.error == StoreError.QuotaExceeded) throw Refused(AbiError.TooLarge(limit.toULong()))
            failed(full.error.describe())
        }
        return JsonNull
    }

    private fun delete(
        state: HostState,
        export: String,
        argument: JsonElement,
    ): JsonElement {
        val kv = kv(state, export)
        val key = key(parse(String.serializer(), argument))
        stored { kv.kvDelete(state.pluginId, key) }
        return JsonNull
    }

    private fun kv(
        state: HostState,
        export: String,
    ): PluginKv {
        state.require(CapabilityLines.KV)
        state.outsideRender(export)
        return state.services.kv ?: throw Refused(AbiError.NotGranted(CapabilityLines.KV))
    }

    private fun key(key: String): String {
        if (key.encodeToByteArray().size > MAX_KEY_BYTES) throw Refused(AbiError.TooLarge(MAX_KEY_BYTES.toULong()))
        return key
    }

    private fun <T> stored(read: () -> T): T =
        try {
            read()
        } catch (failure: StoreException) {
            failed(failure.error.describe())
        }

    private const val NOT_JSON = "the stored value is not JSON"
}
