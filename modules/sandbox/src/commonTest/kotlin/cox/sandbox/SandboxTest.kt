package cox.sandbox

import cox.protocol.LinuxBackend
import cox.protocol.SandboxMode
import cox.sandbox.testkit.FakeHost
import cox.sandbox.testkit.FakeTree
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SandboxTest {
    private val tree = FakeTree(homeDir = "/home/u").dir("/ws")

    private fun sandbox(host: FakeHost) = Sandbox(host, tree)

    private fun scope(
        mode: SandboxMode,
        roots: List<String> = listOf("/ws"),
    ) = SandboxScope(policy(mode), roots, roots)

    @Test
    fun dangerFullAccessRunsTheShellBare() {
        for (host in FakeHost.ALL) {
            val command =
                sandbox(
                    host,
                ).command(scope(SandboxMode.DANGER_FULL_ACCESS, emptyList()), "/bin/sh", "echo hi")
            assertEquals(SandboxedCommand(listOf("/bin/sh", "-c", "echo hi")), command, "${host.os}")
        }
    }

    @Test
    fun writableIsScratchPlusRootsOnlyInWorkspaceWrite() {
        val roots = listOf("/ws")
        val scratch = listOf("/scratch")

        assertEquals(listOf("/scratch", "/ws"), writable(policy(SandboxMode.WORKSPACE_WRITE), roots, scratch))
        assertEquals(listOf("/scratch"), writable(policy(SandboxMode.READ_ONLY), roots, scratch))
    }

    @Test
    fun macosBackendIsSeatbeltAndWrapsTheShell() {
        assertEquals(Backend.SEATBELT, backend(FakeHost.MAC, LinuxBackend.AUTO))

        val argv =
            sandbox(
                FakeHost.MAC,
            ).command(scope(SandboxMode.WORKSPACE_WRITE, emptyList()), "/bin/zsh", "echo hi").argv
        assertEquals(listOf(SANDBOX_EXEC, "-p"), argv.take(2))
        assertTrue(argv[2].startsWith("(version 1)"))
        // The chosen shell is what the profile wraps, not always /bin/sh.
        assertEquals(listOf("/bin/zsh", "-c", "echo hi"), argv.takeLast(3))
    }

    @Test
    fun commandArgvIsWhatEachBackendBuildsFromThePolicy() {
        val shell = listOf("/bin/zsh", "-c", "echo hi")
        for (host in FakeHost.ALL) {
            val sandbox = sandbox(host)
            for (mode in SandboxMode.entries) {
                val scope = scope(mode)
                val scratch = sandbox.scratch(mode)
                val expected =
                    when (sandbox.active(scope.policy)) {
                        Backend.SEATBELT -> {
                            listOf(
                                SANDBOX_EXEC,
                                "-p",
                                Seatbelt.profile(tree, scope.policy, scope.roots, scratch),
                                "--",
                            ) +
                                shell
                        }

                        Backend.BWRAP -> {
                            Bwrap.argv(tree, scope, scratch, shell)
                        }

                        Backend.LANDLOCK, null -> {
                            shell
                        }
                    }
                assertEquals(expected, sandbox.command(scope, "/bin/zsh", "echo hi").argv, "${host.os} $mode")
            }
        }
    }

    @Test
    fun landlockRunsTheShellBareAndHandsTheChildItsRules() {
        val scope =
            SandboxScope(policy(SandboxMode.WORKSPACE_WRITE, writable = listOf("/extra")), listOf("/ws"), listOf("/ws"))

        val command = sandbox(FakeHost.LINUX_LANDLOCK).command(scope, "/bin/bash", "make")

        assertEquals(listOf("/bin/bash", "-c", "make"), command.argv)
        assertEquals(
            LandlockPlan(false, listOf("/var/tmpdir", "/tmp", "/home/u/.cache", "/ws", "/extra")),
            command.landlock,
        )
    }

    @Test
    fun landlockLetsACommandWriteToTheDevicesSeatbeltNames() {
        for (mode in listOf(SandboxMode.WORKSPACE_WRITE, SandboxMode.READ_ONLY)) {
            val plan = sandbox(FakeHost.LINUX_LANDLOCK).command(scope(mode), "/bin/sh", "true").landlock
            assertEquals(listOf("/dev/null", "/dev/tty"), plan?.devices, "$mode")
            for (device in plan?.devices.orEmpty()) {
                assertTrue(
                    "(literal \"$device\")" in Seatbelt.profile(tree, scope(mode).policy, emptyList(), emptyList()),
                )
            }
        }
    }

    @Test
    fun argvWrapsAnInteractiveLoginShellInSeatbelt() {
        val sandbox = sandbox(FakeHost.MAC)
        val scope = scope(SandboxMode.WORKSPACE_WRITE)
        val login = listOf("/bin/zsh", "-l", "-i")

        val argv = sandbox.argv(scope, login)

        assertEquals(listOf(SANDBOX_EXEC, "-p"), argv.take(2))
        assertEquals(Seatbelt.profile(tree, scope.policy, scope.roots, sandbox.scratch(scope.policy.mode)), argv[2])
        assertEquals("--", argv[3])
        assertEquals(login, argv.drop(4))
    }

    @Test
    fun argvRefusesLandlock() {
        val login = listOf("/bin/bash", "-l", "-i")
        val scope = scope(SandboxMode.WORKSPACE_WRITE, emptyList())

        assertFailsWith<UnsupportedOperationException> { sandbox(FakeHost.MAC).wrap(Backend.LANDLOCK, scope, login) }
        assertFailsWith<UnsupportedOperationException> { sandbox(FakeHost.LINUX_LANDLOCK).argv(scope, login) }
    }

    @Test
    fun argvLeavesDangerFullAccessBare() {
        val login = listOf("/bin/zsh", "-l", "-i")

        assertEquals(login, sandbox(FakeHost.MAC).argv(scope(SandboxMode.DANGER_FULL_ACCESS), login))
    }

    @Test
    fun anEmptyProgramIsRefused() {
        assertFailsWith<IllegalArgumentException> {
            sandbox(
                FakeHost.WINDOWS,
            ).argv(scope(SandboxMode.READ_ONLY), emptyList())
        }
    }

    @Test
    fun theLinuxBackendIsBwrapThenLandlockUnlessPinned() {
        assertEquals(Backend.BWRAP, backend(FakeHost.LINUX_BWRAP, LinuxBackend.AUTO))
        assertEquals(Backend.LANDLOCK, backend(FakeHost.LINUX_BWRAP, LinuxBackend.LANDLOCK))
        assertEquals(Backend.LANDLOCK, backend(FakeHost.LINUX_LANDLOCK, LinuxBackend.AUTO))
        assertNull(backend(FakeHost.LINUX_LANDLOCK, LinuxBackend.BWRAP))
        assertNull(backend(FakeHost.LINUX_BWRAP, LinuxBackend.NONE))
        assertNull(backend(FakeHost.LINUX_BARE, LinuxBackend.AUTO))
        assertNull(backend(FakeHost.WINDOWS, LinuxBackend.AUTO))
        assertNull(backend(FakeHost(cox.sandbox.HostOs.MACOS), LinuxBackend.AUTO))
        assertEquals(listOf("seatbelt", "bwrap", "landlock"), Backend.entries.map { it.id })
    }

    @Test
    fun scratchIsTheTempDirAndInWorkspaceWriteAlsoTmpAndTheCache() {
        val sandbox = sandbox(FakeHost.MAC)

        assertEquals(listOf("/var/tmpdir"), sandbox.scratch(SandboxMode.READ_ONLY))
        assertEquals(listOf("/var/tmpdir", "/tmp", "/home/u/.cache"), sandbox.scratch(SandboxMode.WORKSPACE_WRITE))
        assertEquals(
            listOf("/var/tmpdir", "/tmp"),
            Sandbox(FakeHost.MAC, FakeTree()).scratch(SandboxMode.WORKSPACE_WRITE),
        )
    }
}
