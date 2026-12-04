package cox.sandbox

import cox.protocol.SandboxMode
import cox.sandbox.testkit.FakeTree
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SeatbeltTest {
    // Nothing exists in it, so every path stays as given, as on a machine without these directories.
    private val empty = FakeTree()

    private fun policy(
        mode: SandboxMode,
        network: Boolean,
    ) = policy(mode, network, writable = listOf("/extra/out"), readonly = listOf(".git", ".cox"))

    private val roots = listOf("/ws/one")
    private val scratch = listOf("/scratch/tmp")

    @Test
    fun workspaceWriteAllowsTheRootsThenDeniesTheReadOnlySubpaths() {
        val profile = Seatbelt.profile(empty, policy(SandboxMode.WORKSPACE_WRITE, false), roots, scratch)
        val allow = "(allow file-write* (subpath \"/scratch/tmp\") (subpath \"/ws/one\") (subpath \"/extra/out\"))"
        val deny = "(deny file-write* (subpath \"/ws/one/.git\") (subpath \"/ws/one/.cox\"))"

        assertTrue(profile.startsWith("(version 1)\n(deny default)\n"), profile)
        assertTrue(allow in profile, profile)
        assertTrue(deny in profile, profile)
        assertTrue(profile.indexOf(allow) < profile.indexOf(deny), "the deny must come last to win")
        assertFalse("network" in profile, profile)
    }

    @Test
    fun readOnlyWritesOnlyScratch() {
        val profile = Seatbelt.profile(empty, policy(SandboxMode.READ_ONLY, false), roots, scratch)

        assertTrue("(allow file-write* (subpath \"/scratch/tmp\"))" in profile, profile)
        assertFalse("/ws/one" in profile, profile)
        assertFalse("/extra/out" in profile, profile)
    }

    @Test
    fun theNetworkFlagAddsTheRuleAndPathsAreEscaped() {
        val profile =
            Seatbelt.profile(empty, policy(SandboxMode.WORKSPACE_WRITE, true), listOf("/ws/say \"hi\""), emptyList())

        assertTrue(profile.endsWith("(allow network*)\n"), profile)
        assertTrue("(subpath \"/ws/say \\\"hi\\\"\")" in profile, profile)
    }

    @Test
    fun theWholeProfileIsByteForByteTheArchiveText() {
        val tree = FakeTree().dir("/private/tmp/ws").link("/tmp", "/private/tmp")

        val profile = Seatbelt.profile(tree, policy(SandboxMode.READ_ONLY, false), listOf("/tmp/ws"), listOf("/tmp/ws"))

        val expected =
            """
            (version 1)
            (deny default)
            (allow file-read*)
            (allow process-exec)
            (allow process-fork)
            (allow signal (target same-sandbox))
            (allow sysctl-read)
            (allow mach-lookup)
            (allow file-ioctl)
            (allow pseudo-tty)
            (allow ipc-posix*)
            (allow process-info*)
            (allow file-write* (literal "/dev/null") (literal "/dev/tty") (regex #"^/dev/ttys[0-9]+${'$'}"))
            (allow file-write* (subpath "/private/tmp/ws"))
            """.trimIndent() + "\n"
        assertEquals(expected, profile)
    }
}
