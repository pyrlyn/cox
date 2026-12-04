package cox.target

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class ResolveTest {
    private val web = Entry(target = "docker:web")
    private val none: (String) -> Entry? = { null }
    private val noOverride: (Kind) -> String? = { null }
    private val always: (String) -> Boolean = { true }

    private fun resolveEntry(
        entry: Entry,
        override: (Kind) -> String? = noOverride,
        exists: (String) -> Boolean = always,
    ) = resolve("web", posix(), { entry }, override, exists)

    @Test
    fun literalTargetUsesTheFirstExistingCandidate() {
        val want = candidates(Kind.Ssh, posix()).first()
        val got = resolve("ssh:devbox", posix(), none, noOverride) { it == want }
        assertEquals("ssh:devbox", got.target.toString())
        assertEquals(want, got.launcher)
        assertNull(got.cwd)
    }

    @Test
    fun configuredNameBeatsALiteral() {
        val entry = { name: String -> if (name == "ssh:devbox") web else null }
        val got = resolve("ssh:devbox", posix(), entry, noOverride, always)
        assertEquals("docker:web", got.target.toString())
    }

    @Test
    fun dockerContextIsAppliedAndOnlyToDocker() {
        val got = resolveEntry(web.copy(context = "staging"))
        assertEquals(Target.Docker("web", "staging"), got.target)
        assertFailsWith<TargetException.ContextNeedsDocker> {
            resolveEntry(Entry(target = "ssh:box", context = "staging"))
        }
        assertFailsWith<TargetException> { resolveEntry(web.copy(context = "-H x")) }
    }

    @Test
    fun windowsCwdIsASafeToken() {
        // A Windows OpenSSH host gets `--cwd C:\srv\app` from cmd.exe or PowerShell, neither of which treats `\` or
        // `:` as special there.
        for (cwd in listOf("C:\\srv\\app", "D:/work/app", "\\\\host\\share\\app")) {
            assertEquals(cwd, resolveEntry(web.copy(cwd = cwd)).cwd)
        }
        assertFailsWith<TargetException> { resolveEntry(web.copy(cwd = "C:\\Program Files\\app")) }
    }

    @Test
    fun cwdMustBeSafeOnARemoteCommandLine() {
        assertEquals("/srv/app", resolveEntry(web.copy(cwd = "/srv/app")).cwd)
        for (cwd in listOf("/srv/my app", "/srv;rm", "\$HOME", "")) {
            assertFailsWith<TargetException.BadToken>("\"$cwd\" was accepted") { resolveEntry(web.copy(cwd = cwd)) }
        }
    }

    @Test
    fun configuredLauncherMustBeAbsoluteAndPresent() {
        assertFailsWith<TargetException.RelativeLauncher> { resolveEntry(web.copy(program = "docker")) }
        assertFailsWith<TargetException.RelativeLauncher> {
            resolve("docker:web", posix(), none, { "bin/docker" }, always)
        }
        assertFailsWith<TargetException.MissingLauncher> {
            resolveEntry(web.copy(program = "/opt/docker")) { false }
        }
        val got = resolveEntry(web.copy(program = "/opt/docker")) { it == "/opt/docker" }
        assertEquals("/opt/docker", got.launcher)
    }

    @Test
    fun launcherOverrideBeatsTheLookupButNotTheEntryProgram() {
        val byKind = { kind: Kind -> if (kind == Kind.Docker) "/opt/a/docker" else null }
        assertEquals("/opt/a/docker", resolve("docker:web", posix(), none, byKind, always).launcher)
        assertEquals("/opt/b/docker", resolveEntry(web.copy(program = "/opt/b/docker"), byKind).launcher)
    }

    @Test
    fun noLauncherAnywhereIsOneReadableError() {
        val error =
            assertFailsWith<TargetException.NoLauncher> {
                resolve("lima:default", posix(), none, noOverride) { false }
            }
        assertEquals("limactl", error.program)
    }

    @Test
    fun windowsLauncherMustBeAbsoluteOnWindowsRules() {
        val host = windows()
        assertFailsWith<TargetException.RelativeLauncher> {
            resolve("web", host, { web.copy(program = "/usr/bin/docker") }, noOverride, always)
        }
        val got = resolve("web", host, { web.copy(program = "C:\\d\\docker.exe") }, noOverride, always)
        assertEquals("C:\\d\\docker.exe", got.launcher)
    }
}
