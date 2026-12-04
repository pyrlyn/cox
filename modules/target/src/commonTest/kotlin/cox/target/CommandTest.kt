package cox.target

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

internal fun posix(env: Map<String, String> = emptyMap()): Host = Host(HostOs.Posix) { env[it] }

internal fun windows(env: Map<String, String> = emptyMap()): Host = Host(HostOs.Windows) { env[it] }

class CommandTest {
    private fun shape(
        target: Target,
        tty: Tty,
    ): String {
        val command =
            command(
                target,
                "/launch/${target.kind.program}",
                listOf("cox", "app-server", "--stdio"),
                tty,
                posix(),
            )
        return (listOf(command.program) + command.args).joinToString(" ")
    }

    @Test
    fun eachKindBuildsItsLaunchArgv() {
        val targets =
            listOf("ssh:devbox", "docker:web", "lima:default", "colima:dev").map(Target::parse) +
                Target.Docker("web", "remote")
        val out =
            buildString {
                for (target in targets) {
                    for (tty in Tty.entries) append("$target $tty: ${shape(target, tty)}\n")
                }
            }
        // The archive's insta snapshot, verbatim.
        val expected =
            """
            ssh:devbox No: /launch/ssh -T -o BatchMode=yes -o ForwardAgent=no -o ClearAllForwardings=yes -- devbox cox app-server --stdio
            ssh:devbox Yes: /launch/ssh -t -o BatchMode=yes -o ForwardAgent=no -o ClearAllForwardings=yes -- devbox cox app-server --stdio
            docker:web No: /launch/docker exec -i web cox app-server --stdio
            docker:web Yes: /launch/docker exec -i -t web cox app-server --stdio
            lima:default No: /launch/limactl shell --tty=false default cox app-server --stdio
            lima:default Yes: /launch/limactl shell default cox app-server --stdio
            colima:dev No: /launch/colima ssh --profile dev -- cox app-server --stdio
            colima:dev Yes: /launch/colima ssh --profile dev -- cox app-server --stdio
            docker:web No: /launch/docker --context remote exec -i web cox app-server --stdio
            docker:web Yes: /launch/docker --context remote exec -i -t web cox app-server --stdio

            """.trimIndent()
        assertEquals(expected, out)
    }

    @Test
    fun nameThatReadsAsAnOptionNeverReachesACommand() {
        for (target in listOf(
            Target.Ssh("-p22"),
            Target.Docker("-v"),
            Target.Docker("web", "-H"),
            Target.Lima("dev box"),
            Target.Colima(""),
        )) {
            assertFailsWith<TargetException>("$target was accepted") {
                command(target, "/x", listOf("cox"), Tty.No, posix())
            }
        }
        assertFailsWith<TargetException.BadToken> {
            command(Target.Ssh("devbox"), "/x", listOf("a b"), Tty.No, posix())
        }
    }

    @Test
    fun launchKeepsOnlyTheAllowedEnv() {
        // A key in this process must not follow the session to the target: every variable is "set" here.
        val host = Host(HostOs.Posix) { if (it == "ANTHROPIC_API_KEY") "sk-must-not-leave" else "v" }
        for (text in listOf("ssh:devbox", "docker:web", "lima:default", "colima:dev")) {
            val target = Target.parse(text)
            val env = command(target, "/x", listOf("cox"), Tty.No, host).env
            val allowed = keptEnv(target.kind, HostOs.Posix)
            assertTrue(env.keys.all { it in allowed }, "$text: ${env.keys}")
            assertFalse("ANTHROPIC_API_KEY" in env)
            assertEquals(allowed.toSet(), env.keys)
        }
    }

    @Test
    fun unsetVariablesAreNotPassedAsEmpty() {
        val env = command(Target.Ssh("devbox"), "/x", listOf("cox"), Tty.No, posix(mapOf("HOME" to "/h"))).env
        assertEquals(mapOf("HOME" to "/h"), env)
    }

    @Test
    fun windowsKeepsItsOwnList() {
        val env = keptEnv(Kind.Docker, HostOs.Windows)
        assertTrue("SystemRoot" in env && "DOCKER_HOST" in env)
        assertFalse("HOME" in env)
        assertTrue("SSH_AUTH_SOCK" in keptEnv(Kind.Ssh, HostOs.Posix))
        assertTrue("COLIMA_HOME" in keptEnv(Kind.Colima, HostOs.Posix))
    }
}
