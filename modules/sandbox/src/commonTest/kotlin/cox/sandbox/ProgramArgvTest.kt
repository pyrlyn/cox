package cox.sandbox

import cox.protocol.SandboxMode
import cox.sandbox.testkit.FakeHost
import cox.sandbox.testkit.FakeTree
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** A program started by name (an MCP server, an agent) under the policy, through the `exec "$0" "$@"` hop. */
class ProgramArgvTest {
    private val tree = FakeTree(homeDir = "/home/u").dir("/ws").dir("/tmp/plug").file("/tmp/plug/server", "")

    private val scope = SandboxScope(policy(SandboxMode.WORKSPACE_WRITE), listOf("/ws"), listOf("/ws"))

    private val hop = listOf("/bin/sh", "-c", "exec \"\$0\" \"\$@\"")

    @Test
    fun theProgramAndItsArgumentsFollowTheHopUnquoted() {
        val argv = Sandbox(FakeHost.MAC, tree).programArgv(scope, "npx", listOf("-y", "a b; rm -rf /"))
        assertEquals(SANDBOX_EXEC, argv.first())
        assertEquals(hop + listOf("npx", "-y", "a b; rm -rf /"), argv.takeLast(hop.size + 3))
    }

    @Test
    fun bubblewrapMountsBackAProgramUnderThePrivateTmp() {
        val argv = Sandbox(FakeHost.LINUX_BWRAP, tree).programArgv(scope, "/tmp/plug/server", emptyList())
        val end = argv.indexOf("--")
        assertTrue(argv.subList(0, end).windowed(3).contains(listOf("--ro-bind", "/tmp/plug", "/tmp/plug")), "$argv")
        assertEquals(hop + "/tmp/plug/server", argv.drop(end + 1))
    }

    @Test
    fun landlockCannotCarryTheWrapAndDangerFullAccessRunsTheHopBare() {
        assertFailsWith<UnsupportedOperationException> {
            Sandbox(FakeHost.LINUX_LANDLOCK, tree).programArgv(scope, "server", emptyList())
        }
        val bare = SandboxScope(policy(SandboxMode.DANGER_FULL_ACCESS), listOf("/ws"), listOf("/ws"))
        assertEquals(hop + "server", Sandbox(FakeHost.MAC, tree).programArgv(bare, "server", emptyList()))
    }
}
