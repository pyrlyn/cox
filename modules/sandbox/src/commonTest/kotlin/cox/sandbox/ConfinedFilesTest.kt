package cox.sandbox

import cox.protocol.ToolError
import cox.sandbox.testkit.FakeTree
import kotlin.test.Test
import kotlin.test.assertEquals

// The common pieces every ConfinedFiles implementation shares; the contract itself is tested against the fake in the
// testkit and against the real filesystem in the platform tests.
class ConfinedFilesTest {
    @Test
    fun theTempNameIsAHiddenSiblingStampedWithPidAndClock() {
        assertEquals(".a.txt.cox-tmp-17-123456789", tempName("a.txt", 17, 123_456_789))
        assertEquals(".cox-write.cox-tmp-1-2", tempName(null, 1, 2))
    }

    @Test
    fun aRealPathMustLieInsideTheCanonicalRoots() {
        val tree = FakeTree().dir("/private/var/ws").link("/var", "/private/var")

        checkInsideRoots(tree, "/private/var/ws/a.txt", listOf("/var/ws"))
        val error = assertConfined { checkInsideRoots(tree, "/private/var/other", listOf("/var/ws")) }
        assertEquals(ToolError.Confined("/private/var/other", "/var/ws"), error)
    }
}
