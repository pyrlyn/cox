package cox.target

/**
 * A process to start and nothing more: the caller owns stdio and `kill on drop`. The process must start with
 * exactly [env] as its environment and nothing inherited, because a key in the session's process must not follow
 * the session to the target.
 */
public data class LaunchCommand(
    public val program: String,
    public val args: List<String>,
    public val env: Map<String, String>,
)

/** Whether the remote command gets a terminal. */
public enum class Tty {
    /** A pipe: the app-server protocol, or a script. */
    No,

    /** A pseudo-terminal: an interactive shell in the target. */
    Yes,
}

private val POSIX_ENV = listOf("HOME", "USER", "LOGNAME", "PATH", "LANG", "TERM", "COLORTERM")
private val WINDOWS_ENV =
    listOf("SystemRoot", "USERPROFILE", "USERNAME", "APPDATA", "LOCALAPPDATA", "PATH", "PATHEXT", "TERM")

private val DOCKER_ENV =
    listOf("DOCKER_HOST", "DOCKER_CONTEXT", "DOCKER_CONFIG", "DOCKER_CERT_PATH", "DOCKER_TLS_VERIFY")

/**
 * The variables a launcher may still see, per kind and OS. `PATH` stays because colima finds `limactl` and docker
 * finds its credential helpers through it; the launcher itself was not found through `PATH`.
 */
public fun keptEnv(
    kind: Kind,
    os: HostOs,
): List<String> {
    val base = if (os == HostOs.Windows) WINDOWS_ENV else POSIX_ENV
    val extra =
        when (kind) {
            Kind.Ssh -> listOf("SSH_AUTH_SOCK")
            Kind.Docker -> DOCKER_ENV
            Kind.Lima -> listOf("LIMA_HOME")
            Kind.Colima -> listOf("COLIMA_HOME", "LIMA_HOME")
        }
    return base + extra
}

/** The scrubbed environment of a launcher of [kind]: the kept variables that are set. */
internal fun scrubbedEnv(
    kind: Kind,
    host: Host,
): Map<String, String> = keptEnv(kind, host.os).mapNotNull { key -> host.env(key)?.let { key to it } }.toMap()

/**
 * [launcher] running [remote] inside [target], not yet started.
 *
 * Names are re-checked here, not only when parsed, because a [Target] can also be built by hand; every [remote]
 * token is checked because three of the launchers join them into a shell string.
 */
public fun command(
    target: Target,
    launcher: String,
    remote: List<String>,
    tty: Tty,
    host: Host,
): LaunchCommand {
    checkName(target.name)
    remote.forEach(::checkToken)
    return LaunchCommand(launcher, launchArgs(target, tty) + remote, scrubbedEnv(target.kind, host))
}

private fun launchArgs(
    target: Target,
    tty: Tty,
): List<String> =
    when (target) {
        // `--` ends ssh's options, so a host can never be read as one.
        is Target.Ssh -> {
            listOf(if (tty == Tty.Yes) "-t" else "-T") +
                listOf(
                    "-o",
                    "BatchMode=yes",
                    "-o",
                    "ForwardAgent=no",
                    "-o",
                    "ClearAllForwardings=yes",
                    "--",
                    target.host,
                )
        }

        is Target.Docker -> {
            dockerArgs(target, tty)
        }

        // `--tty` is limactl's global flag: "Set to false for automation".
        is Target.Lima -> {
            listOf("shell") + (if (tty == Tty.No) listOf("--tty=false") else emptyList()) + target.instance
        }

        // `--profile` is colima's persistent root flag; `ssh` passes what follows `--` through to the VM.
        is Target.Colima -> {
            listOf("ssh", "--profile", target.profile, "--")
        }
    }

private fun dockerArgs(
    target: Target.Docker,
    tty: Tty,
): List<String> {
    // `--context` is docker's global flag, so it precedes `exec`.
    val context =
        target.context
            ?.let {
                checkName(it)
                listOf("--context", it)
            }.orEmpty()
    return context + listOf("exec", "-i") + (if (tty == Tty.Yes) listOf("-t") else emptyList()) + target.container
}
