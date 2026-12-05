package cox.pluginhost

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * An in-memory kv behind `cox_kv_get`, `cox_kv_put` and `cox_kv_delete`, and a `cox_notify` that accepts, filled
 * through the seam K7h fills for real: enough for the archive's example plugins to keep their counters.
 */
internal class TestHostFunctions {
    val values = HashMap<String, JsonElement>()
    val notices = ArrayList<String>()

    fun functions(): HostFunctions =
        HostFunctions
            .stubs()
            .with(host("cox_kv_get")) { _, argument -> HostReplies.ok(values[key(argument)] ?: JsonNull) }
            .with(host("cox_kv_put")) { _, argument ->
                val put = Json.parseToJsonElement(argument.decodeToString()).jsonObject
                values[put.getValue("key").jsonPrimitive.content] = put.getValue("value")
                HostReplies.ok()
            }.with(host("cox_kv_delete")) { _, argument -> HostReplies.ok().also { values.remove(key(argument)) } }
            .with(host("cox_notify")) { _, argument -> HostReplies.ok().also { notices += argument.decodeToString() } }

    private fun key(argument: ByteArray): String =
        Json.parseToJsonElement(argument.decodeToString()).jsonPrimitive.content

    private fun host(name: String) = HostImport(HostFunctions.HOST_MODULE, name)
}
