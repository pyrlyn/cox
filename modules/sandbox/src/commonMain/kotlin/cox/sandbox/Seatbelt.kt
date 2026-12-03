package cox.sandbox

import cox.protocol.SandboxMode
import cox.protocol.SandboxPolicy

/** Seatbelt profile text for `sandbox-exec`: pure text, built and tested everywhere; only running it needs macOS. */
internal object Seatbelt {
    /** What a shell on a PTY needs to run at all; writes and the network stay denied unless a later rule allows. */
    private val BASE =
        listOf(
            "(version 1)",
            "(deny default)",
            "(allow file-read*)",
            "(allow process-exec)",
            "(allow process-fork)",
            "(allow signal (target same-sandbox))",
            "(allow sysctl-read)",
            "(allow mach-lookup)",
            "(allow file-ioctl)",
            "(allow pseudo-tty)",
            "(allow ipc-posix*)",
            "(allow process-info*)",
            """(allow file-write* (literal "/dev/null") (literal "/dev/tty") (regex #"^/dev/ttys[0-9]+${'$'}"))""",
        ).joinToString("\n", postfix = "\n")

    /**
     * The profile for [policy] over the workspace [roots]; [scratch] is writable in every mode. Later rules win in
     * Seatbelt, so the read-only subpaths are denied after the roots are allowed.
     */
    fun profile(
        paths: PathProbe,
        policy: SandboxPolicy,
        roots: List<String>,
        scratch: List<String>,
    ): String =
        buildString {
            append(BASE)
            val writable = writable(policy, roots, scratch)
            if (writable.isNotEmpty()) append(rule(paths, "allow file-write*", writable))
            val readonly = readonly(paths.style, policy, roots)
            if (policy.mode == SandboxMode.WORKSPACE_WRITE && readonly.isNotEmpty()) {
                append(rule(paths, "deny file-write*", readonly))
            }
            if (policy.network) append("(allow network*)\n")
        }

    // Seatbelt matches the path the kernel sees, so symlinked roots (`/tmp`, `/var`) are resolved first; a path that
    // does not exist yet stays as given.
    private fun rule(
        paths: PathProbe,
        head: String,
        targets: List<String>,
    ): String = targets.joinToString("", "($head", ")\n") { " (subpath \"${escape(paths.canonicalize(it) ?: it)}\")" }

    private fun escape(s: String): String = s.replace("\\", "\\\\").replace("\"", "\\\"")
}
