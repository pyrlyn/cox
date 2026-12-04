package cox.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** How far a command the model runs may reach. */
@Serializable
public enum class SandboxMode {
    /** No writes anywhere. */
    @SerialName("read-only")
    READ_ONLY,

    /** Writes stay under the workspace roots. */
    @SerialName("workspace-write")
    WORKSPACE_WRITE,

    /** No sandbox at all; only an explicit opt-in turns this on. */
    @SerialName("danger-full-access")
    DANGER_FULL_ACCESS,
}

/** Which mechanism confines a command on Linux. */
@Serializable
public enum class LinuxBackend {
    /** bubblewrap when it works on this host, Landlock otherwise. */
    @SerialName("auto")
    AUTO,

    /** bubblewrap only. */
    @SerialName("bwrap")
    BWRAP,

    /** Landlock and seccomp only. */
    @SerialName("landlock")
    LANDLOCK,

    /** No confinement on Linux; the surface warns and every exec call asks. */
    @SerialName("none")
    NONE,
}

/** The `[sandbox]` section as configured. A [SandboxPolicy] is what one call runs under. */
@Serializable
public data class SandboxConfig(
    /** The mode commands run in; a project config may not set full access. */
    public val mode: SandboxMode = SandboxMode.WORKSPACE_WRITE,
    /** Whether a command may reach the network; a project config may not turn it on. */
    public val network: Boolean = false,
    /** Writable roots beyond the workspace. */
    public val writable: List<String> = emptyList(),
    /** Paths inside the workspace that stay read-only even when the workspace is writable. */
    public val readonlyInWorkspace: List<String> = DEFAULT_READONLY,
    /** The Linux mechanism. */
    public val linuxBackend: LinuxBackend = LinuxBackend.AUTO,
) {
    /** The policy a call runs under when nothing narrows this section further. */
    public fun policy(): SandboxPolicy = SandboxPolicy(mode, network, writable, readonlyInWorkspace, linuxBackend)

    public companion object {
        /**
         * Version control, agent and cloud-credential directories of a repository: a command that could rewrite
         * them could change what the next command, or the next session, is allowed to do.
         */
        public val DEFAULT_READONLY: List<String> = listOf(".git", ".cox", ".claude", ".agents", ".codex", ".aws")
    }
}

/** The sandbox settings in effect for one call. */
public data class SandboxPolicy(
    /** The mode in effect. */
    public val mode: SandboxMode = SandboxMode.WORKSPACE_WRITE,
    /** Whether the network is reachable. */
    public val network: Boolean = false,
    /** Writable roots beyond the workspace. */
    public val writable: List<String> = emptyList(),
    /** Paths inside the workspace that stay read-only. */
    public val readonlyInWorkspace: List<String> = SandboxConfig.DEFAULT_READONLY,
    /** The Linux mechanism; ignored on other systems. */
    public val linuxBackend: LinuxBackend = LinuxBackend.AUTO,
)
