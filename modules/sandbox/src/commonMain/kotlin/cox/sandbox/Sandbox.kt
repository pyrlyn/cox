package cox.sandbox

import cox.protocol.SandboxMode
import cox.protocol.SandboxPolicy

/** Part of macOS since 10.5; an absolute path because the sandbox must not depend on what `PATH` resolves. */
internal const val SANDBOX_EXEC: String = "/usr/bin/sandbox-exec"

private const val POSIX_SHELL = "/bin/sh"

// `$0` and `$@` are the program and its arguments, appended after the line: nothing is quoted into it.
private const val EXEC_ARGV = "exec \"\$0\" \"\$@\""

/** What one call is confined to: the policy and the workspace roots it applies over. */
public data class SandboxScope(
    /** The sandbox settings in effect. */
    public val policy: SandboxPolicy,
    /** Every workspace root, writable or not; bubblewrap keeps the non-writable ones read-only. */
    public val roots: List<String>,
    /** The roots a command may write in workspace-write. */
    public val writableRoots: List<String>,
)

/**
 * The device files a command may open for writing under every backend: the Seatbelt profile names them, bubblewrap
 * mounts a fresh `/dev`, and Landlock is told through [LandlockPlan.devices]. Without `/dev/null` a line that discards
 * output fails; `/dev/tty` is the command's own terminal.
 */
internal val WRITABLE_DEVICES: List<String> = listOf("/dev/null", "/dev/tty")

/**
 * What the platform must apply in the child between fork and exec when the backend is Landlock: read access beneath
 * `/`, full access beneath [writable], write access to [devices], and, unless [network] is allowed, a seccomp filter
 * that makes `connect` and `socket(AF_INET | AF_INET6)` fail with `EPERM`. Landlock rules only grant, so a read-only
 * subpath inside a writable root cannot be expressed; that guarantee needs bubblewrap.
 */
public data class LandlockPlan(
    /** Whether the network stays reachable; when false the network filter is loaded. */
    public val network: Boolean,
    /** Every path the command may write beneath. */
    public val writable: List<String>,
    /** The device files the command may also write to, in every mode. */
    public val devices: List<String> = WRITABLE_DEVICES,
)

/** A confined command: run [argv], applying [landlock] in the child first when it is set. */
public data class SandboxedCommand(
    /** The program and its arguments, already wrapped by Seatbelt or bubblewrap when they confine it. */
    public val argv: List<String>,
    /** The Landlock rules the child applies itself; null for every other backend. */
    public val landlock: LandlockPlan? = null,
)

/**
 * The sandbox front door: turns a shell command, or any program argv, plus the call's policy into what confines it
 * on this host. Separate from the shell tool so the tool only knows it runs a command, and so every backend shares
 * one policy-to-paths translation and `doctor` has one place to ask.
 */
public class Sandbox(
    private val host: HostProbe,
    private val paths: PathProbe,
) {
    /** The backend that confines commands under [policy]: none for danger-full-access, otherwise the host's. */
    public fun active(policy: SandboxPolicy): Backend? =
        if (policy.mode == SandboxMode.DANGER_FULL_ACCESS) null else backend(host, policy.linuxBackend)

    /**
     * Runs [command] through `[shell] -c` under the scope's policy: wrapped by the backend, bare for
     * danger-full-access and hosts without one, or bare with a [LandlockPlan] for the child to apply. [shell] is an
     * absolute path the caller resolved from its own allowlist; the sandbox never looks a program up on `PATH`.
     */
    public fun command(
        scope: SandboxScope,
        shell: String,
        command: String,
    ): SandboxedCommand {
        val argv = listOf(shell, "-c", command)
        return when (val backend = active(scope.policy)) {
            Backend.LANDLOCK -> {
                val writablePaths = writable(scope.policy, scope.writableRoots, scratch(scope.policy.mode))
                SandboxedCommand(argv, LandlockPlan(scope.policy.network, writablePaths))
            }

            else -> {
                SandboxedCommand(wrap(backend, scope, argv))
            }
        }
    }

    /**
     * The argv that runs [program] (an absolute path and its arguments, such as a login shell in a PTY) under the
     * scope's policy, exactly as [command] wraps a shell. Landlock is refused with [UnsupportedOperationException]:
     * it confines the child in a hook a caller holding only an argv cannot carry.
     */
    public fun argv(
        scope: SandboxScope,
        program: List<String>,
    ): List<String> = wrap(active(scope.policy), scope, program)

    /**
     * The argv that runs [program] with [args] (a server, an agent: anything started by name rather than as a shell
     * line) under the scope's policy. The backend wraps `/bin/sh -c 'exec "$0" "$@"'` with the program and its
     * arguments after it, so `PATH` is searched inside the sandbox and no argument is ever quoted into a shell line.
     * Under bubblewrap the directory holding [program] is mounted back if it lives under the private `/tmp`. Landlock
     * is refused as in [argv]; danger-full-access and a host with no backend get the hop bare, and deciding whether
     * that is acceptable is the caller's.
     */
    public fun programArgv(
        scope: SandboxScope,
        program: String,
        args: List<String>,
    ): List<String> {
        val backend = active(scope.policy)
        val wrapped = wrap(backend, scope, listOf(POSIX_SHELL, "-c", EXEC_ARGV, program) + args)
        return if (backend == Backend.BWRAP) Bwrap.exposeUnderPrivateTmp(paths, wrapped, listOf(program)) else wrapped
    }

    /** The one place a policy becomes an argv; [backend] is a parameter so the Landlock refusal is testable. */
    internal fun wrap(
        backend: Backend?,
        scope: SandboxScope,
        program: List<String>,
    ): List<String> {
        require(program.isNotEmpty()) { "sandbox: empty program argv" }
        val scratch = scratch(scope.policy.mode)
        return when (backend) {
            Backend.SEATBELT -> {
                listOf(SANDBOX_EXEC, "-p", Seatbelt.profile(paths, scope.policy, scope.writableRoots, scratch), "--") +
                    program
            }

            Backend.BWRAP -> {
                Bwrap.argv(paths, scope, scratch, program)
            }

            Backend.LANDLOCK -> {
                throw UnsupportedOperationException(
                    "sandbox: landlock cannot wrap an argv; it needs the child's pre_exec",
                )
            }

            null -> {
                program
            }
        }
    }

    /** The directories every command may write in [mode]; see the shared translation. */
    internal fun scratch(mode: SandboxMode): List<String> = scratchDirs(mode, host.tempDir(), paths)
}
