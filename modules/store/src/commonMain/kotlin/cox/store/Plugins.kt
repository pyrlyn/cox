package cox.store

import cox.protocol.GrantScope
import cox.protocol.KV_PLUGIN_LIMIT
import cox.protocol.KV_VALUE_LIMIT
import cox.protocol.PluginGrant
import cox.protocol.PluginStore
import cox.protocol.StoreError
import cox.protocol.StoreException
import cox.store.db.PluginsQueries
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

// Plugin grants and the plugins' kv rows. The scope is stored as `user` or `project:<root>`, the archive's text.

private const val USER_SCOPE = "user"
private const val PROJECT_SCOPE = "project:"

/** This store as the plugin host and `cox plugin` read and write grants and kv through it. */
public fun SqliteStore.plugins(): PluginStore = SqlitePlugins(this)

private class SqlitePlugins(
    private val store: SqliteStore,
) : PluginStore {
    private val connection get() = store.connection

    override suspend fun grantGet(
        pluginId: String,
        scope: GrantScope,
        digest: String,
    ): PluginGrant? {
        val row = connection.use { it.pluginsQueries.grantGet(pluginId, scope.text(), digest).executeAsOneOrNull() }
        // The row matched the scope's own text, so it is that scope.
        return row?.let {
            PluginGrant(
                pluginId = it.plugin_id,
                scope = scope,
                digest = it.digest,
                capabilities = json(it.capabilities),
                enabled = it.enabled != 0L,
                source = json(it.source),
                decidedAt = it.decided_at,
            )
        }
    }

    override suspend fun grantPut(grant: PluginGrant) {
        connection.immediate {
            it.pluginsQueries.grantPut(
                grant.pluginId,
                grant.scope.text(),
                grant.digest,
                grant.capabilities.toString(),
                if (grant.enabled) 1L else 0L,
                grant.source.toString(),
                grant.decidedAt,
            )
        }
    }

    override suspend fun grantSetEnabled(
        pluginId: String,
        scope: GrantScope,
        digest: String,
        enabled: Boolean,
    ) {
        val found =
            connection.immediate {
                val queries = it.pluginsQueries
                val count = queries.grantCount(pluginId, scope.text(), digest).executeAsOne()
                if (count > 0) queries.grantSetEnabled(if (enabled) 1L else 0L, pluginId, scope.text(), digest)
                count > 0
            }
        if (!found) throw StoreException(StoreError.NotFound)
    }

    override suspend fun grantsDelete(pluginId: String) {
        connection.immediate { it.pluginsQueries.grantsDelete(pluginId) }
    }

    override suspend fun kvGet(
        pluginId: String,
        key: String,
    ): ByteArray? = connection.use { it.pluginsQueries.kvGet(pluginId, key).executeAsOneOrNull() }

    override suspend fun kvPut(
        pluginId: String,
        key: String,
        value: ByteArray,
    ) {
        if (value.size > KV_VALUE_LIMIT) throw StoreException(StoreError.QuotaExceeded)
        val updated = store.timestamp()
        // The quota read and the write see one snapshot, or two writers could each pass the check and go over together.
        val fits = connection.immediate { put(it.pluginsQueries, pluginId, key, value, updated) }
        if (!fits) throw StoreException(StoreError.QuotaExceeded)
    }

    override suspend fun kvDelete(
        pluginId: String,
        key: String,
    ) {
        connection.immediate { it.pluginsQueries.kvDelete(pluginId, key) }
    }

    override suspend fun kvDeleteAll(pluginId: String) {
        connection.immediate { it.pluginsQueries.kvDeleteAll(pluginId) }
    }

    private fun put(
        queries: PluginsQueries,
        pluginId: String,
        key: String,
        value: ByteArray,
        updated: String,
    ): Boolean {
        val others = queries.kvOtherBytes(pluginId, key).executeAsOne()
        if (others + value.size > KV_PLUGIN_LIMIT) return false
        queries.kvPut(pluginId, key, value, updated)
        return true
    }

    // A JSON text that no longer parses is damage to the file, not a row to default.
    private fun json(text: String) =
        try {
            Json.parseToJsonElement(text)
        } catch (e: SerializationException) {
            throw StoreException(StoreError.Corrupt(store.dbFile.toString()), e)
        }
}

private fun GrantScope.text(): String =
    when (this) {
        GrantScope.User -> USER_SCOPE
        is GrantScope.Project -> PROJECT_SCOPE + root
    }
