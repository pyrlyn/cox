package cox.target

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LauncherTest {
    private val hosts = listOf(HostOs.Posix, HostOs.Windows)

    @Test
    fun launcherLookupNeverUsesPath() {
        // PATH points at a directory holding fake launchers; the lookup may read nothing but SystemRoot.
        val read = mutableListOf<String>()
        for (os in hosts) {
            val host =
                Host(os) {
                    read += it
                    if (it == "PATH") "/tmp/fake-bin" else null
                }
            for (kind in Kind.entries) {
                for (candidate in candidates(kind, host)) {
                    assertTrue(isAbsolute(candidate, os), "$candidate is relative")
                }
                assertNull(find(kind, host) { it.startsWith("/tmp/fake-bin") })
                assertNull(find(kind, host) { false })
            }
        }
        assertTrue(read.all { it == "SystemRoot" }, "$read")
    }

    @Test
    fun firstExistingCandidateWins() {
        for (os in hosts) {
            val host = Host(os) { null }
            for (kind in Kind.entries) {
                val all = candidates(kind, host)
                val last = all.lastOrNull() ?: continue
                assertEquals(last, find(kind, host) { it == last })
                assertEquals(all.first(), find(kind, host) { true })
            }
        }
    }

    @Test
    fun windowsSshFollowsSystemRoot() {
        assertEquals(
            listOf("D:\\Win\\System32\\OpenSSH\\ssh.exe"),
            candidates(Kind.Ssh, windows(mapOf("SystemRoot" to "D:\\Win"))),
        )
        assertEquals(
            listOf("C:\\Windows\\System32\\OpenSSH\\ssh.exe"),
            candidates(Kind.Ssh, windows()),
        )
        assertTrue(candidates(Kind.Lima, windows()).isEmpty())
        assertEquals("/opt/homebrew/bin/colima", candidates(Kind.Colima, posix()).first())
    }

    @Test
    fun absolutePathFollowsThePlatform() {
        assertTrue(isAbsolute("/usr/bin/ssh", HostOs.Posix))
        assertTrue(!isAbsolute("docker", HostOs.Posix) && !isAbsolute("C:\\docker.exe", HostOs.Posix))
        assertTrue(isAbsolute("C:\\docker.exe", HostOs.Windows) && isAbsolute("\\\\host\\share\\d.exe", HostOs.Windows))
        assertTrue(!isAbsolute("\\docker.exe", HostOs.Windows) && !isAbsolute("C:docker.exe", HostOs.Windows))
        assertFalse(isAbsolute("/usr/bin/ssh", HostOs.Windows))
    }
}
