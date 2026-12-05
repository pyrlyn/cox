package cox.pluginhost

import cox.protocol.StoreError
import cox.protocol.StoreException
import kotlin.test.assertNotNull

/**
 * A scratch [PluginKv] in memory with the archive store's quotas (`plugin_kv` in `cox-store`): a value over
 * [PluginKv.VALUE_LIMIT], or a plugin's values together over [PluginKv.PLUGIN_LIMIT] with the key being written
 * counted once, is [StoreError.QuotaExceeded].
 */
internal class ScratchKv : PluginKv {
    val values = HashMap<Pair<String, String>, ByteArray>()

    override fun kvGet(
        pluginId: String,
        key: String,
    ): ByteArray? = values[pluginId to key]

    override fun kvPut(
        pluginId: String,
        key: String,
        value: ByteArray,
    ) {
        if (value.size > PluginKv.VALUE_LIMIT) throw StoreException(StoreError.QuotaExceeded)
        val others = values.filterKeys { it.first == pluginId && it.second != key }.values.sumOf { it.size }
        if (others + value.size > PluginKv.PLUGIN_LIMIT) throw StoreException(StoreError.QuotaExceeded)
        values[pluginId to key] = value
    }

    override fun kvDelete(
        pluginId: String,
        key: String,
    ) {
        values.remove(pluginId to key)
    }
}

/** What the plugin's import [name] answers [argument] with while [export] runs, as the reply's text. */
internal fun HostEnv.reply(
    name: String,
    export: String,
    argument: String,
    module: String = HostFunctions.HOST_MODULE,
): String {
    val function = assertNotNull(functions()[HostImport(module, name)], "$module $name")
    return function.invoke(HostCall(pluginId, export), argument.encodeToByteArray()).decodeToString()
}

/** The replies the archive's tests compare against. */
internal object Replies {
    const val OK_NULL = """{"Ok":null}"""
    const val NOT_IN_THIS_CONTEXT = """{"Err":{"kind":"not_in_this_context"}}"""

    fun notGranted(capability: String) = """{"Err":{"kind":"not_granted","capability":"$capability"}}"""

    fun failed(message: String) = """{"Err":{"kind":"failed","message":"$message"}}"""

    fun tooLarge(limit: Int) = """{"Err":{"kind":"too_large","limit":$limit}}"""
}
