package cox.pluginhost

import cox.protocol.PluginStore
import kotlinx.coroutines.runBlocking

/**
 * [PluginKv] over the store's kv rows. The store enforces the quotas, so the host checks nothing of its own. The host
 * functions run on the plugin's worker, which may block, so each call waits for the store there.
 */
public class StoreKv(
    private val store: PluginStore,
) : PluginKv {
    override fun kvGet(
        pluginId: String,
        key: String,
    ): ByteArray? = runBlocking { store.kvGet(pluginId, key) }

    override fun kvPut(
        pluginId: String,
        key: String,
        value: ByteArray,
    ): Unit = runBlocking { store.kvPut(pluginId, key, value) }

    override fun kvDelete(
        pluginId: String,
        key: String,
    ): Unit = runBlocking { store.kvDelete(pluginId, key) }
}
