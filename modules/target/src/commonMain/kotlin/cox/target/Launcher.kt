package cox.target

private const val DEFAULT_WINDOWS_ROOT = "C:\\Windows"

private val DOCKER_POSIX =
    listOf(
        "/opt/homebrew/bin/docker",
        "/usr/local/bin/docker",
        "/usr/bin/docker",
        "/Applications/Docker.app/Contents/Resources/bin/docker",
    )

private val VM_TOOL_DIRS = listOf("/opt/homebrew/bin", "/usr/local/bin", "/usr/bin", "/home/linuxbrew/.linuxbrew/bin")

/**
 * The absolute paths [kind]'s launcher may be at, most preferred first. `PATH` is never consulted: a repository or a
 * compromised `PATH` entry must not choose the program that receives the session.
 */
public fun candidates(
    kind: Kind,
    host: Host,
): List<String> =
    when (host.os) {
        HostOs.Windows -> {
            windowsCandidates(kind, host)
        }

        HostOs.Posix -> {
            when (kind) {
                Kind.Ssh -> listOf("/usr/bin/ssh")
                Kind.Docker -> DOCKER_POSIX
                Kind.Lima, Kind.Colima -> VM_TOOL_DIRS.map { "$it/${kind.program}" }
            }
        }
    }

private fun windowsCandidates(
    kind: Kind,
    host: Host,
): List<String> =
    when (kind) {
        // `SystemRoot` is the only place Windows says where it is installed; the default fits every stock machine.
        Kind.Ssh -> listOf("${host.env("SystemRoot") ?: DEFAULT_WINDOWS_ROOT}\\System32\\OpenSSH\\ssh.exe")

        Kind.Docker -> listOf("C:\\Program Files\\Docker\\Docker\\resources\\bin\\docker.exe")

        // Lima and Colima have no Windows build.
        Kind.Lima, Kind.Colima -> emptyList()
    }

/** The first of [kind]'s candidates [exists] accepts. */
public fun find(
    kind: Kind,
    host: Host,
    exists: (String) -> Boolean,
): String? = candidates(kind, host).firstOrNull(exists)
