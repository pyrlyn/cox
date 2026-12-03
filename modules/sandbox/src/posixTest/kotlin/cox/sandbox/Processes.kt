package cox.sandbox

import cox.protocol.LinuxBackend
import cox.protocol.SandboxMode
import cox.protocol.SandboxPolicy
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import platform.posix.ESRCH
import platform.posix.errno
import platform.posix.getenv
import platform.posix.kill
import platform.posix.usleep
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

// Helpers for the tests that start real processes under /bin/sh.

/** A bare environment: the runner passes nothing else on, so the shell finds its tools only through this. */
val SHELL_ENV: Map<String, String> = mapOf("PATH" to "/usr/bin:/bin")

private const val POLL_MICROS = 50_000u
private const val POLLS = 40

/** `/bin/sh -c [line]` in [cwd] with [SHELL_ENV] and nothing else. */
fun shell(
    cwd: String,
    line: String,
): ChildCommand = ChildCommand(listOf("/bin/sh", "-c", line), cwd, SHELL_ENV)

/** A run's output as text, without the `\r` the terminal adds before each `\n`. */
fun CommandRun.text(): String = raw.decodeToString().replace("\r", "")

/** Runs [command] on the real runner, collecting every chunk the callback saw. */
suspend fun runCollecting(
    command: ChildCommand,
    timeout: Duration = 30.seconds,
    chunks: MutableList<ByteArray> = mutableListOf(),
): CommandRun = PosixCommandRunner.run(command, timeout) { chunks += it }

/**
 * Whether [pid] stops existing within two seconds (it may take an init process a moment to reap a killed orphan).
 * Blocking on purpose: under `runTest` a `delay` would not wait at all.
 */
fun goneSoon(pid: Int): Boolean {
    repeat(POLLS) {
        if (kill(pid, 0) != 0 && errno == ESRCH) return true
        usleep(POLL_MICROS)
    }
    return false
}

/**
 * `/bin/sh -c [line]` in [root] under the host's real sandbox, [root] being the one writable workspace root: what the
 * archive's sandbox tests ran through the bash tool.
 */
suspend fun sandboxed(
    root: String,
    mode: SandboxMode,
    network: Boolean,
    line: String,
    linux: LinuxBackend = LinuxBackend.AUTO,
): CommandRun {
    val policy = SandboxPolicy(mode = mode, network = network, linuxBackend = linux)
    val scope = SandboxScope(policy, listOf(root), listOf(root))
    return runCollecting(Sandbox(PosixHostProbe, PosixPathProbe).command(scope, "/bin/sh", line).child(root, SHELL_ENV))
}

/** The pid a test command wrote to [path]. */
fun pidIn(path: String): Int = plainRead(path).trim().toInt()

/** `$HOME`: the sandbox tests need a place outside the always-writable temp directory. */
@OptIn(ExperimentalForeignApi::class)
fun home(): String = checkNotNull(getenv("HOME")?.toKString()) { "HOME" }
