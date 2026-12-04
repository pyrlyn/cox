package cox.mcp

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** `COX_KEYRING=off` keeps the binary away from the OS keyring; the real one is never opened by a test. */
class PlatformKeyringTest {
    @Test
    fun offFindsNothingAndRefusesToWrite() =
        runTest {
            val keyring = platformKeyring(mapOf("COX_KEYRING" to "off"))
            assertNull(keyring.get("mcp/x"))
            val refused = assertFailsWith<CredentialException> { keyring.set("mcp/x", "{}") }
            assertEquals("keyring disabled by COX_KEYRING", refused.message)
            keyring.delete("mcp/x")
        }
}
