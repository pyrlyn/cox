package cox.session

import cox.protocol.Config
import cox.protocol.DesktopConfig
import cox.protocol.LaunchersConfig
import cox.protocol.TargetConfig
import cox.target.Host
import cox.target.HostOs
import cox.target.Resolved
import cox.target.TargetException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

private val POSIX = Host(HostOs.Posix) { null }

private fun resolved(
    config: Config,
    text: String,
): Resolved = resolveTarget(config, text, POSIX) { true }

/** Ported from the archive's `cox-session/src/targets.rs` tests. */
class TargetsTest {
    @Test
    fun remoteHostsReadAsSshTargets() {
        val config =
            Config(
                desktop = DesktopConfig(remoteHosts = listOf("devbox", "lab")),
                targets = mapOf("lab" to TargetConfig("docker:lab")),
            )
        assertEquals("ssh:devbox", resolved(config, "devbox").target.toString())
        assertEquals(listOf("lab" to "docker:lab", "devbox" to "ssh:devbox"), configuredTargets(config))
    }

    @Test
    fun configuredNameWinsOverLiteral() {
        val config = Config(targets = mapOf("ssh:devbox" to TargetConfig("lima:vm")))
        assertEquals("lima:vm", resolved(config, "ssh:devbox").target.toString())
        assertEquals("ssh:devbox", resolved(Config(), "ssh:devbox").target.toString())
    }

    @Test
    fun relativeLauncherIsRefused() {
        assertFailsWith<TargetException.RelativeLauncher> {
            resolved(Config(launchers = LaunchersConfig(docker = "docker")), "docker:web")
        }
        val absolute = resolved(Config(launchers = LaunchersConfig(docker = "/opt/docker")), "docker:web")
        assertEquals("/opt/docker", absolute.launcher)
    }

    @Test
    fun cwdWithSpacesIsRefused() {
        val config = Config(targets = mapOf("web" to TargetConfig("docker:web", cwd = "/srv/my app")))
        assertFailsWith<TargetException.BadToken> { resolved(config, "web") }
    }
}
