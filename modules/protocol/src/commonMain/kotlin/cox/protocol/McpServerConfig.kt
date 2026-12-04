package cox.protocol

import kotlinx.serialization.Serializable

/**
 * One MCP server, as `[mcp.servers.<name>]`, a `.mcp.json` entry or a plugin declares it. It lives here, beside the
 * rest of the config, because the config layer reads it and the MCP client starts it, and neither depends on the
 * other.
 */
@Serializable
public data class McpServerConfig(
    /** Stdio launch command, for a local server. */
    public val command: String? = null,
    /** Arguments to [command]. */
    public val args: List<String> = emptyList(),
    /** Remote URL, for a Streamable HTTP server; [command] wins when both are set. */
    public val url: String? = null,
    /** Extra environment variables for a stdio server, on top of [CHILD_ENV_ALLOWLIST]. */
    public val env: Map<String, String> = emptyMap(),
    /**
     * Whether a stdio server runs under the sandbox policy. `false` opts this one named server out; `.mcp.json` and
     * `~/.claude.json` carry no such switch, so only cox's own config can turn it off. Irrelevant to a [url] server.
     */
    public val sandbox: Boolean = true,
)
