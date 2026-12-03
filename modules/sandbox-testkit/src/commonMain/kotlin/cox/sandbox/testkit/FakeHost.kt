package cox.sandbox.testkit

import cox.sandbox.HostOs
import cox.sandbox.HostProbe

/** A test double: host facts given up front instead of probed. */
public class FakeHost(
    override val os: HostOs,
    private val sandboxExec: Boolean = false,
    private val bwrap: Boolean = false,
    private val landlock: Boolean = false,
    private val tmp: String = "/var/tmpdir",
) : HostProbe {
    override fun sandboxExecInstalled(): Boolean = sandboxExec

    override fun bwrapWorks(): Boolean = bwrap

    override fun landlockSupported(): Boolean = landlock

    override fun tempDir(): String = tmp

    /** The hosts the backend choice distinguishes. */
    public companion object {
        /** macOS with `sandbox-exec`. */
        public val MAC: FakeHost = FakeHost(HostOs.MACOS, sandboxExec = true)

        /** Linux where bubblewrap runs and Landlock is supported. */
        public val LINUX_BWRAP: FakeHost = FakeHost(HostOs.LINUX, bwrap = true, landlock = true)

        /** Linux with Landlock but no working bubblewrap. */
        public val LINUX_LANDLOCK: FakeHost = FakeHost(HostOs.LINUX, landlock = true)

        /** Linux with neither. */
        public val LINUX_BARE: FakeHost = FakeHost(HostOs.LINUX)

        /** Windows. */
        public val WINDOWS: FakeHost = FakeHost(HostOs.WINDOWS)

        /** Every host above. */
        public val ALL: List<FakeHost> = listOf(MAC, LINUX_BWRAP, LINUX_LANDLOCK, LINUX_BARE, WINDOWS)
    }
}
