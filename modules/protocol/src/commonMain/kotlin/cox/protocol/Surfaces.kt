package cox.protocol

import kotlinx.serialization.Serializable

// The config sections the surfaces read: MCP servers, run targets and the launchers that reach them. A project config
// can set none of the server or target tables: the config module's guard list reverts them.

/** `[mcp]`. */
@Serializable
public data class McpConfig(
    /** `--no-mcp` turns it off for one invocation. */
    public val enabled: Boolean = true,
    /** Seconds a handshake and each call may take. */
    public val timeoutS: Int = DEFAULT_TIMEOUT_S,
    /** Whether MCP tools are deferred: found through `tool_search` instead of sent in every request. */
    public val deferred: Boolean = true,
    /** `[mcp.servers.<name>]`, user config only. */
    public val servers: Map<String, McpServerConfig> = emptyMap(),
) {
    public companion object {
        public const val DEFAULT_TIMEOUT_S: Int = 30
    }
}

/** One `[targets.<name>]`: a machine or container a whole session can run on. */
@Serializable
public data class TargetConfig(
    /** Where it runs, as `kind:name`. */
    public val target: String = "",
    /** Directory on the target the session starts in. */
    public val cwd: String? = null,
    /** `docker --context`; docker targets only. */
    public val context: String? = null,
    /** Absolute launcher path for this target alone. */
    public val program: String? = null,
)

/** `[launchers]`: absolute paths of the programs that reach a target, one per kind. */
@Serializable
public data class LaunchersConfig(
    public val ssh: String? = null,
    public val docker: String? = null,
    public val limactl: String? = null,
    public val colima: String? = null,
)

/** The part of `[desktop]` the command line reads. */
@Serializable
public data class DesktopConfig(
    /** ssh aliases the desktop app offers; each is also the target `ssh:<alias>`. */
    public val remoteHosts: List<String> = emptyList(),
)
