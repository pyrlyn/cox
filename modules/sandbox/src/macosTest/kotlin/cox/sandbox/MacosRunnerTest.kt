package cox.sandbox

import cox.protocol.ToolError
import cox.protocol.ToolException
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MacosRunnerTest {
    private val scratch = ScratchDir()

    @AfterTest
    fun removeScratch() {
        scratch.close()
    }

    @Test
    fun hostProbeFindsSeatbeltAndNoLinuxBackend() {
        assertEquals(HostOs.MACOS, PosixHostProbe.os)
        assertTrue(PosixHostProbe.sandboxExecInstalled())
        assertFalse(PosixHostProbe.landlockSupported())
        assertFalse(PosixHostProbe.bwrapWorks())
    }

    @Test
    fun aLandlockPlanIsRefusedRatherThanSkipped() =
        runTest {
            val plan = LandlockPlan(network = false, writable = listOf(scratch.base))
            val command = SandboxedCommand(listOf("/bin/sh", "-c", "touch ran"), plan).child(scratch.base, SHELL_ENV)
            assertEquals(ToolError.Io, assertFailsWith<ToolException> { runCollecting(command) }.error)
            assertFalse(PosixPathProbe.exists("${scratch.base}/ran"))
        }
}
