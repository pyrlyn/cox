package cox.pluginhost

import cox.pluginapi.Capabilities
import cox.pluginapi.PluginManifest
import cox.protocol.GrantScope
import cox.protocol.PluginGrant
import cox.protocol.PluginStore
import cox.protocol.StoreError
import cox.protocol.StoreException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

/** Grants in memory: what the lifecycle reads through [PluginStore], without a database. */
internal class MemoryPluginStore(
    private val failReads: Boolean = false,
) : PluginStore {
    val grants = LinkedHashMap<Triple<String, GrantScope, String>, PluginGrant>()

    override suspend fun grantGet(
        pluginId: String,
        scope: GrantScope,
        digest: String,
    ): PluginGrant? {
        if (failReads) throw StoreException(StoreError.Io)
        return grants[Triple(pluginId, scope, digest)]
    }

    override suspend fun grantPut(grant: PluginGrant) {
        grants[Triple(grant.pluginId, grant.scope, grant.digest)] = grant
    }

    override suspend fun grantSetEnabled(
        pluginId: String,
        scope: GrantScope,
        digest: String,
        enabled: Boolean,
    ) {
        val key = Triple(pluginId, scope, digest)
        val grant = grants[key] ?: throw StoreException(StoreError.NotFound)
        grants[key] = grant.copy(enabled = enabled)
    }

    override suspend fun grantsDelete(pluginId: String) {
        grants.keys.removeAll { it.first == pluginId }
    }

    override suspend fun kvGet(
        pluginId: String,
        key: String,
    ): ByteArray? = null

    override suspend fun kvPut(
        pluginId: String,
        key: String,
        value: ByteArray,
    ) = Unit

    override suspend fun kvDelete(
        pluginId: String,
        key: String,
    ) = Unit

    override suspend fun kvDeleteAll(pluginId: String) = Unit
}

class EffectiveGrantsTest {
    private val kv = PluginManifest(1u, id = "kv", version = "1", name = "Kv", capabilities = Capabilities(kv = true))
    private val net = kv.copy(id = "net", capabilities = Capabilities(net = listOf("example.com")))

    private fun loaded(
        manifest: PluginManifest,
        source: PluginSource = PluginSource.USER,
    ) = DiscoveredPlugin(manifest.id, source, "/p/${manifest.id}", PackageState.Loaded(manifest, "d-${manifest.id}"))

    private fun grantFor(
        manifest: PluginManifest,
        scope: GrantScope = GrantScope.User,
        enabled: Boolean = true,
    ) = PluginGrant(
        manifest.id,
        scope,
        "d-${manifest.id}",
        JsonArray(capabilityList(manifest).map(::JsonPrimitive)),
        enabled,
        JsonObject(emptyMap()),
        "2026-12-05T00:00:00Z",
    )

    @Test
    fun manifestOnlyGivesEveryRequestedLine() {
        assertEquals(setOf("kv"), EffectiveGrants.ManifestOnly.lines(kv))
    }

    @Test
    fun onlyAGrantedPluginGetsItsLines() =
        runBlocking {
            val store = MemoryPluginStore()
            store.grantPut(grantFor(kv))
            store.grantPut(grantFor(net, enabled = false))
            val found = Discovered(listOf(loaded(kv), loaded(net)), emptyList())

            val grants = EffectiveGrants.granted(found, store, projectRoot = null)

            assertEquals(setOf("kv"), grants.lines(kv))
            assertEquals(emptySet(), grants.lines(net), "a disabled grant gives nothing")
            assertEquals(
                emptySet(),
                grants.lines(kv.copy(version = "2")),
                "another manifest under the id gives nothing",
            )
        }

    @Test
    fun aProjectPluginNeedsAGrantForItsRoot() =
        runBlocking {
            val store = MemoryPluginStore()
            store.grantPut(grantFor(kv, GrantScope.Project("/other")))
            val found = Discovered(listOf(loaded(kv, PluginSource.PROJECT)), emptyList())

            assertEquals(emptySet(), EffectiveGrants.granted(found, store, "/repo").lines(kv))
            store.grantPut(grantFor(kv, GrantScope.Project("/repo")))
            assertEquals(setOf("kv"), EffectiveGrants.granted(found, store, "/repo").lines(kv))
        }

    @Test
    fun anUnreadableStoreOrNoStoreCountsAsNoGrant() =
        runBlocking {
            val found = Discovered(listOf(loaded(kv)), emptyList())

            assertEquals(
                emptySet(),
                EffectiveGrants.granted(found, MemoryPluginStore(failReads = true), null).lines(kv),
            )
            assertEquals(emptySet(), EffectiveGrants.granted(found, null, null).lines(kv))
        }
}
