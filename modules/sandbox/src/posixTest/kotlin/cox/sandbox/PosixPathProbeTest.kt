package cox.sandbox

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PosixPathProbeTest {
    private val scratch = ScratchDir()
    private val base = scratch.base

    @AfterTest
    fun removeScratch() {
        scratch.close()
    }

    // `alias/..` is the parent of the link's target, not of the link, which is what confine relies on.
    @Test
    fun theProbeResolvesSymlinksAndDoesNotFollowADanglingOne() {
        makeDir("$base/real")
        makeDir("$base/real/inner")
        makeLink("$base/real/inner", "$base/alias")
        makeLink("$base/missing", "$base/dangling")

        assertEquals("$base/real", PosixPathProbe.canonicalize("$base/alias/.."))
        assertTrue(PosixPathProbe.isDirectory("$base/alias"))
        assertTrue(isSymlink("$base/alias"))
        assertFalse(PosixPathProbe.exists("$base/dangling"))
        assertNull(PosixPathProbe.canonicalize("$base/dangling"))
    }
}
