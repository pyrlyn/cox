package cox.store

import cox.protocol.GrantScope
import cox.protocol.KV_PLUGIN_LIMIT
import cox.protocol.KV_VALUE_LIMIT
import cox.protocol.PluginGrant
import cox.protocol.StoreError
import cox.protocol.StoreException
import cox.store.testkit.withHome
import cox.store.testkit.withStore
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PluginsTest {
    private val v1 =
        PluginGrant(
            pluginId = "git-glance",
            scope = GrantScope.User,
            digest = "digest-v1",
            capabilities = Json.parseToJsonElement("""["events:turn_started"]"""),
            enabled = true,
            source = Json.parseToJsonElement("""{"kind":"path","path":"/plugins/git-glance"}"""),
            decidedAt = "2026-01-01T00:00:00.000Z",
        )

    /** Ported from `grant_rows_are_per_digest`. */
    @Test
    fun aNewDigestIsANewRowAndDeleteRemovesEveryRow() =
        withHome { home ->
            withStore(home) { store ->
                val plugins = store.plugins()
                val v2 =
                    v1.copy(
                        digest = "digest-v2",
                        capabilities = Json.parseToJsonElement("""["events:turn_started","kv"]"""),
                    )
                plugins.grantPut(v1)
                plugins.grantPut(v2)

                assertEquals(v1, plugins.grantGet("git-glance", GrantScope.User, "digest-v1"))
                assertEquals(v2, plugins.grantGet("git-glance", GrantScope.User, "digest-v2"))
                assertNull(plugins.grantGet("git-glance", GrantScope.User, "digest-v3"))

                plugins.grantsDelete("git-glance")
                assertNull(plugins.grantGet("git-glance", GrantScope.User, "digest-v1"))
                assertNull(plugins.grantGet("git-glance", GrantScope.User, "digest-v2"))
            }
        }

    @Test
    fun aProjectScopeIsItsOwnKeyAndReadsBack() =
        withHome { home ->
            withStore(home) { store ->
                val plugins = store.plugins()
                val project = v1.copy(scope = GrantScope.Project("/work/repo"))
                plugins.grantPut(project)

                assertEquals(project, plugins.grantGet("git-glance", GrantScope.Project("/work/repo"), "digest-v1"))
                assertNull(plugins.grantGet("git-glance", GrantScope.User, "digest-v1"))
                assertNull(plugins.grantGet("git-glance", GrantScope.Project("/work/other"), "digest-v1"))
            }
        }

    @Test
    fun disablingFlipsOnlyEnabledAndAMissingGrantIsNotFound() =
        withHome { home ->
            withStore(home) { store ->
                val plugins = store.plugins()
                plugins.grantPut(v1)
                plugins.grantSetEnabled("git-glance", GrantScope.User, "digest-v1", false)

                assertEquals(v1.copy(enabled = false), plugins.grantGet("git-glance", GrantScope.User, "digest-v1"))
                val missing =
                    assertFailsWith<StoreException> {
                        plugins.grantSetEnabled("git-glance", GrantScope.User, "digest-v9", false)
                    }
                assertEquals(StoreError.NotFound, missing.error)
            }
        }

    /** Ported from `kv_quota_rejects_oversize_value`. */
    @Test
    fun theKvQuotaRefusesAnOversizeValueAndAFullPlugin() =
        withHome { home ->
            withStore(home) { store ->
                val plugins = store.plugins()
                val tooBig =
                    assertFailsWith<StoreException> {
                        plugins.kvPut(
                            "git-glance",
                            "big",
                            ByteArray(KV_VALUE_LIMIT + 1),
                        )
                    }
                assertEquals(StoreError.QuotaExceeded, tooBig.error)

                // Each value fits alone, but sixteen of them fill the plugin's quota; one more byte goes over it.
                val chunk = ByteArray(KV_VALUE_LIMIT)
                for (i in 0 until KV_PLUGIN_LIMIT / KV_VALUE_LIMIT) plugins.kvPut("git-glance", "k$i", chunk)
                val full = assertFailsWith<StoreException> { plugins.kvPut("git-glance", "one-more", ByteArray(1)) }
                assertEquals(StoreError.QuotaExceeded, full.error)

                // Saving a stored key again does not count its old value twice.
                plugins.kvPut("git-glance", "k0", chunk)
            }
        }

    /** Ported from `kv_delete_all_removes_only_that_plugin` and `kv_delete_removes_only_that_key`. */
    @Test
    fun kvDeletesTouchOnlyWhatTheyName() =
        withHome { home ->
            withStore(home) { store ->
                val plugins = store.plugins()
                plugins.kvPut("git-glance", "a", "1".encodeToByteArray())
                plugins.kvPut("other-plugin", "a", "2".encodeToByteArray())
                plugins.kvPut("git-glance", "b", "3".encodeToByteArray())

                plugins.kvDelete("git-glance", "b")
                plugins.kvDelete("git-glance", "missing")
                assertNull(plugins.kvGet("git-glance", "b"))
                assertContentEquals("1".encodeToByteArray(), plugins.kvGet("git-glance", "a"))

                plugins.kvDeleteAll("git-glance")
                assertNull(plugins.kvGet("git-glance", "a"))
                assertContentEquals("2".encodeToByteArray(), plugins.kvGet("other-plugin", "a"))
            }
        }

    @Test
    fun aGrantWhoseJsonDoesNotParseIsCorrupt() =
        withHome { home ->
            withStore(home) { store ->
                store.connection.immediate { db ->
                    db.pluginsQueries.grantPut("p", "user", "d", "not json", 1L, "{}", "2026-01-01T00:00:00Z")
                }
                val damaged = assertFailsWith<StoreException> { store.plugins().grantGet("p", GrantScope.User, "d") }
                assertTrue(damaged.error is StoreError.Corrupt, damaged.error.toString())
            }
        }
}
