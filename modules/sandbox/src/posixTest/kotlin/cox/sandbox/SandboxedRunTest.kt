package cox.sandbox

import cox.protocol.LinuxBackend
import cox.protocol.SandboxMode
import cox.protocol.SandboxPolicy
import kotlinx.coroutines.test.runTest
import platform.posix.getpid
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The sandbox's three guarantees through the real runner, on whatever backend this host has: no writes outside the
 * workspace, `.git` read-only inside it, no network unless allowed. One class for Seatbelt, bubblewrap and Landlock,
 * as the archive's macOS and Linux files asserted the same things; a Linux host with no backend skips, and Landlock
 * skips the `.git` carve-out it cannot express.
 */
class SandboxedRunTest {
    private val scratch = ScratchDir()

    @AfterTest
    fun removeScratch() {
        scratch.close()
    }

    private fun active(): Backend? =
        Sandbox(PosixHostProbe, PosixPathProbe).active(SandboxPolicy(linuxBackend = LinuxBackend.AUTO))

    private fun skipped(why: String): Boolean {
        println("skipped: $why")
        return true
    }

    @Test
    fun workspaceWriteAllowsWritesInsideTheRoot() =
        runTest {
            if (active() == null && skipped("no sandbox backend on this host")) return@runTest
            val run = sandboxed(scratch.base, SandboxMode.WORKSPACE_WRITE, false, "echo in > inside")
            assertEquals(0, run.code, run.text())
            assertEquals("in\n", plainRead("${scratch.base}/inside"))
        }

    /** `2>/dev/null` is in every other shell line a model writes; a sandbox that refuses it breaks them all. */
    @Test
    fun aCommandMayDiscardOutput() =
        runTest {
            if (active() == null && skipped("no sandbox backend on this host")) return@runTest
            val run = sandboxed(scratch.base, SandboxMode.WORKSPACE_WRITE, false, "echo gone > /dev/null && echo kept")
            assertEquals("kept\n", run.text())
        }

    @Test
    fun deniesWritesOutsideTheRoot() =
        runTest {
            val backend = active()
            if (backend == null && skipped("no sandbox backend on this host")) return@runTest
            // The temp directory is writable by design, so the escape target is under $HOME.
            val outside = "${home()}/.cox-sandbox-escape-${getpid()}"
            val run = sandboxed(scratch.base, SandboxMode.WORKSPACE_WRITE, false, "echo x > '$outside'")
            val leaked = PosixPathProbe.exists(outside)
            if (leaked) removeFile(outside)
            assertFalse(leaked, "the sandbox let a write escape to $outside")
            assertNotEquals(0, run.code, run.text())
            if (backend == Backend.SEATBELT) assertTrue("Operation not permitted" in run.text(), run.text())
        }

    @Test
    fun keepsGitReadOnlyInsideTheRoot() =
        runTest {
            val backend = active()
            if (backend == null && skipped("no sandbox backend on this host")) return@runTest
            // Landlock rules only grant; a read-only subpath inside a writable root needs bind mounts.
            if (backend == Backend.LANDLOCK && skipped("landlock cannot carve out .git")) return@runTest
            makeDir("${scratch.base}/.git")
            writeText("${scratch.base}/.git/HEAD", "ref: refs/heads/main\n")
            val run = sandboxed(scratch.base, SandboxMode.WORKSPACE_WRITE, false, "echo broken > .git/HEAD")
            assertNotEquals(0, run.code, run.text())
            assertEquals("ref: refs/heads/main\n", plainRead("${scratch.base}/.git/HEAD"))
        }

    @Test
    fun readOnlyDeniesWritesInsideTheRoot() =
        runTest {
            if (active() == null && skipped("no sandbox backend on this host")) return@runTest
            // The temp directory stays writable in read-only mode too, and bubblewrap would hide a root under /tmp,
            // so the root lives under $HOME.
            val root = "${home()}/.cox-sandbox-ro-${getpid()}"
            makeDir(root)
            try {
                val run = sandboxed(root, SandboxMode.READ_ONLY, false, "echo in > inside")
                val leaked = PosixPathProbe.exists("$root/inside")
                if (leaked) removeFile("$root/inside")
                assertFalse(leaked, "read-only let a write through")
                assertNotEquals(0, run.code, run.text())
            } finally {
                removeDir(root)
            }
        }

    @Test
    fun blocksTheNetworkUnlessAllowed() =
        runTest {
            if (active() == null && skipped("no sandbox backend on this host")) return@runTest
            // A listener on this host instead of the archive's example.com: no test reaches outside, and the allowed
            // run proves the blocked one failed for the sandbox and not for want of a server.
            Loopback().use { listener ->
                val line = "curl -sS --max-time 2 http://127.0.0.1:${listener.port}/"
                val blocked = sandboxed(scratch.base, SandboxMode.WORKSPACE_WRITE, false, line)
                assertNotEquals(0, blocked.code, blocked.text())
                assertTrue("curl: (" in blocked.text(), blocked.text())
                assertFalse(listener.reached(), "a blocked command reached the listener")
                sandboxed(scratch.base, SandboxMode.WORKSPACE_WRITE, true, line)
                assertTrue(listener.reached(), "an allowed command never reached the listener")
            }
        }
}
