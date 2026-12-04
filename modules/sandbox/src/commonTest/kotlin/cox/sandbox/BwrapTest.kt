package cox.sandbox

import cox.protocol.SandboxMode
import cox.sandbox.testkit.FakeTree
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BwrapTest {
    private val shell = listOf("/bin/sh", "-c", "echo hi")

    private fun policy(
        mode: SandboxMode,
        network: Boolean,
    ) = policy(mode, network, readonly = listOf(".git"))

    private fun triple(
        flag: String,
        path: String,
    ) = "$flag $path $path"

    // A workspace root under /tmp is still bound, so the command's cwd exists inside the private /tmp.
    @Test
    fun workspaceWriteBindsTheRootAndRebindsGitReadOnly() {
        val tree = FakeTree().dir("/tmp/ws1/.git")
        val roots = listOf("/tmp/ws1")

        val argv =
            Bwrap.argv(
                tree,
                SandboxScope(policy(SandboxMode.WORKSPACE_WRITE, false), roots, roots),
                emptyList(),
                shell,
            )

        val joined = argv.joinToString(" ")
        assertTrue(joined.startsWith("bwrap --unshare-user --unshare-pid --die-with-parent --ro-bind / /"), joined)
        assertTrue(triple("--bind", "/tmp/ws1") in joined, joined)
        assertTrue(triple("--ro-bind", "/tmp/ws1/.git") in joined, joined)
        assertTrue("--unshare-net" in joined, joined)
        assertTrue(joined.endsWith("-- /bin/sh -c echo hi"), joined)
        assertTrue(
            joined.indexOf(triple("--bind", "/tmp/ws1")) < joined.indexOf(triple("--ro-bind", "/tmp/ws1/.git")),
            "the read-only bind must come last to win",
        )
        val expected =
            listOf(
                "bwrap",
                "--unshare-user",
                "--unshare-pid",
                "--die-with-parent",
                "--ro-bind",
                "/",
                "/",
                "--tmpfs",
                "/tmp",
                "--proc",
                "/proc",
                "--dev",
                "/dev",
                "--bind",
                "/tmp/ws1",
                "/tmp/ws1",
                "--ro-bind",
                "/tmp/ws1/.git",
                "/tmp/ws1/.git",
                "--unshare-net",
                "--",
            ) + shell
        assertEquals(expected, argv)
    }

    @Test
    fun readOnlyBindsNothingWritableAndTheNetworkFlagDropsUnshareNet() {
        val tree = FakeTree().dir("/w/root")
        val roots = listOf("/w/root")

        val argv = Bwrap.argv(tree, SandboxScope(policy(SandboxMode.READ_ONLY, true), roots, roots), emptyList(), shell)

        val joined = argv.joinToString(" ")
        assertFalse("--bind " in joined, joined)
        assertFalse("--unshare-net" in joined, joined)
    }

    @Test
    fun nonWritableWorkspaceRootsStayReadOnly() {
        val tree = FakeTree().dir("/w/main").dir("/w/worktree")
        val scope =
            SandboxScope(
                policy(SandboxMode.WORKSPACE_WRITE, false),
                listOf("/w/worktree", "/w/main"),
                listOf("/w/worktree"),
            )

        val joined = Bwrap.argv(tree, scope, emptyList(), shell).joinToString(" ")

        assertTrue(triple("--bind", "/w/worktree") in joined, joined)
        assertTrue(triple("--ro-bind", "/w/main") in joined, joined)
        assertFalse(triple("--bind", "/w/main") in joined, joined)
    }

    @Test
    fun missingSourcesAndScratchUnderTmpAreSkipped() {
        val tree = FakeTree().dir("/tmp")
        val missing = listOf("/definitely/not/here")

        val argv =
            Bwrap.argv(
                tree,
                SandboxScope(policy(SandboxMode.WORKSPACE_WRITE, false), missing, missing),
                listOf("/tmp"),
                shell,
            )

        val joined = argv.joinToString(" ")
        assertFalse("/definitely/not/here" in joined, joined)
        assertFalse("--bind /tmp /tmp" in joined, joined)
    }

    @Test
    fun theExposedMountIsTheProgramTreeUnderTmpAndNotTmpItself() {
        val empty = FakeTree()

        assertEquals("/tmp/pkg", Bwrap.exposeMount(empty, "/tmp/pkg/bin/server", emptyList()))
        assertEquals("/tmp/server", Bwrap.exposeMount(empty, "/tmp/server", emptyList()))
        assertNull(Bwrap.exposeMount(empty, "/tmp", emptyList()))
        assertNull(Bwrap.exposeMount(empty, "/usr/bin/sh", emptyList()))
    }

    @Test
    fun theExposedMountNeitherCoversNorHidesAWritableBind() {
        val empty = FakeTree()
        val writable = listOf("--bind", "/tmp/foo/nested", "/tmp/foo/nested")

        assertNull(
            Bwrap.exposeMount(empty, "/tmp/foo/nested/bin/server", writable),
            "a program inside a writable root is already visible",
        )
        assertEquals(
            "/tmp/foo/elsewhere",
            Bwrap.exposeMount(empty, "/tmp/foo/elsewhere/server", writable),
            "a wider mount would hide the writable bind",
        )
    }

    @Test
    fun exposingAProgramUnderTmpBindsOnlyItsDirectoryJustBeforeTheSeparator() {
        val tree =
            FakeTree()
                .file(
                    "/tmp/cox-run/run",
                    "#!/bin/sh",
                ).file("/tmp/sibling", "secret")
                .link("/opt/run", "/tmp/cox-run/run")
        val built =
            Bwrap.argv(
                tree,
                SandboxScope(policy(SandboxMode.READ_ONLY, false), emptyList(), emptyList()),
                emptyList(),
                shell,
            )

        val exposed = Bwrap.exposeUnderPrivateTmp(tree, built, listOf("/tmp/cox-run/run", "/opt/run", "/tmp/gone/x"))

        val at = built.indexOf("--")
        assertEquals(built.take(at) + listOf("--ro-bind", "/tmp/cox-run", "/tmp/cox-run") + built.drop(at), exposed)
        assertEquals(
            listOf("no", "separator"),
            Bwrap.exposeUnderPrivateTmp(tree, listOf("no", "separator"), listOf("/tmp/cox-run/run")),
        )
    }
}
