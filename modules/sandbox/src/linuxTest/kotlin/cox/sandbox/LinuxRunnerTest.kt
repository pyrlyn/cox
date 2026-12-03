package cox.sandbox

import cox.protocol.LinuxBackend
import cox.protocol.SandboxMode
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import kotlinx.coroutines.test.runTest
import platform.posix.getenv
import platform.posix.getpid
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * What only Linux has: the backend CI pins, and the Landlock plan and network filter the child applies to itself,
 * forced even on a host where bubblewrap would win, so the C that installs them always runs where the kernel can.
 */
class LinuxRunnerTest {
    private val scratch = ScratchDir()

    @AfterTest
    fun removeScratch() {
        scratch.close()
    }

    /** CI runs the suite with and without `bwrap` and pins which backend each job must pick, so no silent fallback. */
    @OptIn(ExperimentalForeignApi::class)
    @Test
    fun picksTheBackendTheJobExpects() {
        assertEquals(HostOs.LINUX, PosixHostProbe.os)
        val got = backend(PosixHostProbe, LinuxBackend.AUTO)?.id ?: "none"
        val want = getenv("COX_EXPECT_SANDBOX")?.toKString()
        if (want != null) assertEquals(want, got)
    }

    @Test
    fun landlockDeniesWritesOutsideTheWritablePaths() =
        runTest {
            if (!PosixHostProbe.landlockSupported()) return@runTest println("skipped: no Landlock on this kernel")
            val outside = "${home()}/.cox-landlock-escape-${getpid()}"
            val run = landlocked("echo in > inside; echo x > '$outside'", network = false)
            val leaked = PosixPathProbe.exists(outside)
            if (leaked) removeFile(outside)
            assertFalse(leaked, "landlock let a write escape to $outside")
            assertNotEquals(0, run.code, run.text())
            assertEquals("in\n", plainRead("${scratch.base}/inside"))
        }

    @Test
    fun landlockFilterBlocksTheNetworkUnlessAllowed() =
        runTest {
            if (!PosixHostProbe.landlockSupported()) return@runTest println("skipped: no Landlock on this kernel")
            Loopback().use { listener ->
                val line = "curl -sS --max-time 2 http://127.0.0.1:${listener.port}/"
                val blocked = landlocked(line, network = false)
                assertTrue("curl: (" in blocked.text(), blocked.text())
                assertFalse(listener.reached(), "the network filter let a connection through")
                landlocked(line, network = true)
                assertTrue(listener.reached(), "an allowed command never reached the listener")
            }
        }

    private suspend fun landlocked(
        line: String,
        network: Boolean,
    ): CommandRun = sandboxed(scratch.base, SandboxMode.WORKSPACE_WRITE, network, line, LinuxBackend.LANDLOCK)
}
