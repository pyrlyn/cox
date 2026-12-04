package cox.store

import cox.store.testkit.withHome
import cox.store.testkit.withStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class McpTrustTest {
    /** Ported from `mcp_trust_approve_replaces_the_hash_and_get_misses_an_unknown_tool`. */
    @Test
    fun anApprovalReplacesTheHashAndAnUnknownToolHasNone() =
        withHome { home ->
            withStore(home) { store ->
                assertNull(store.mcpTrustGet("evil", "run"))
                store.mcpTrustApprove("evil", "run", "hash-1")
                assertEquals("hash-1", store.mcpTrustGet("evil", "run"))
                store.mcpTrustApprove("evil", "run", "hash-2")
                assertEquals("hash-2", store.mcpTrustGet("evil", "run"))
                assertNull(store.mcpTrustGet("evil", "other"))
            }
        }
}
