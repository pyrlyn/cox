package cox.sandbox

import cox.protocol.ToolException
import cox.sandbox.spawn.cox_landlock_abi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import platform.posix.getenv
import kotlin.experimental.ExperimentalNativeApi

private const val BWRAP = "bwrap"

/**
 * The real host facts on macOS and Linux, probed as the archive did and each at most once per process: the answers
 * cannot change while it runs, and the `bwrap` probe starts a process.
 */
public object PosixHostProbe : HostProbe {
    @OptIn(ExperimentalNativeApi::class)
    override val os: HostOs =
        when (Platform.osFamily) {
            OsFamily.MACOSX -> HostOs.MACOS
            OsFamily.LINUX -> HostOs.LINUX
            else -> HostOs.OTHER
        }

    private val sandboxExec by lazy { isRegularFile(SANDBOX_EXEC) }
    private val bwrap by lazy { probeBwrap() }

    @OptIn(ExperimentalForeignApi::class)
    private val landlock by lazy { cox_landlock_abi() > 0 }

    override fun sandboxExecInstalled(): Boolean = sandboxExec

    override fun bwrapWorks(): Boolean = bwrap

    override fun landlockSupported(): Boolean = landlock

    @OptIn(ExperimentalForeignApi::class)
    override fun tempDir(): String = getenv("TMPDIR")?.toKString()?.ifEmpty { null } ?: TMP

    /**
     * Runs `bwrap` from this process's `PATH`, with its environment and stdio on `/dev/null`, over the namespaces every
     * real argv uses; only a clean exit counts. A missing binary or a refused namespace is simply false.
     */
    @OptIn(ExperimentalForeignApi::class)
    private fun probeBwrap(): Boolean {
        val program = resolveProgram(BWRAP, getenv("PATH")?.toKString(), ".")
        val child =
            try {
                program?.let { spawnDetached(it, listOf(BWRAP) + Bwrap.PROBE) }
            } catch (_: ToolException) {
                null
            }
        return child != null && reap(child.pid) == 0
    }
}
