package cox.config

import cox.protocol.CoreError

/** Where a config value came from, lowest first; a later layer wins. [label] is what `--sources` prints. */
public enum class Layer(
    public val label: String,
) {
    DEFAULT("default"),
    USER("user"),
    PROJECT("project"),
    CLAUDE_SETTINGS("claude-settings"),
    ENV("env"),
    FLAG("flag"),
}

/** A config value cox cannot run with; [error] names the dotted key. */
public class ConfigException(
    public val error: CoreError.Config,
    cause: Throwable? = null,
) : Exception("${error.key}: ${error.message}", cause) {
    public constructor(key: String, message: String, cause: Throwable? = null) :
        this(CoreError.Config(key, message), cause)
}

/** The project layer set [key], which only the user may set or widen, so it was reverted to [revertedTo]. */
public data class GuardViolation(
    public val key: String,
    public val projectValue: String,
    public val revertedTo: String,
) {
    /** Why a project may not set this key, one line for a warning or a settings screen. */
    public val reason: String get() = GUARD_REASONS[key] ?: GUARD_REASON

    internal companion object {
        const val GUARD_REASON: String = "A project may not weaken this setting"

        val GUARD_REASONS: Map<String, String> =
            listOf("budget.session_usd", "budget.monthly_usd", "budget.warn_at")
                .associateWith { "A project may not raise a budget above your own" } +
                mapOf(
                    "core.max_concurrent_subagents" to "A project may not run more subagents at once than you allow",
                    "core.workspace_roots" to "A project may not widen the directories tools can reach",
                    "memory.dir" to "A project may not choose where your memory files are read and written",
                    "providers.*.base_url" to "A project may not choose where your API keys are sent",
                    "providers.*.api_key_env" to "A project may not choose which API key a provider sends",
                    "providers" to "A project may not add a model provider",
                    "permissions.mode" to "A project may not widen the permission mode beyond yours",
                    "permissions.approval" to "A project may not loosen the approval policy beyond yours",
                    "permissions.allow" to "A project may not allow a tool call",
                    "sandbox.mode" to "A project may not turn the sandbox off",
                    "sandbox.network" to "A project may not turn on sandbox network access",
                    "sandbox.writable" to "A project may not widen where the sandbox can write",
                    "plugins.enabled" to "A project may not turn plugins back on",
                    "tiers.think.confirm" to "A project may not skip the think tier's confirmation",
                    "mcp.servers" to "A project may not choose which MCP servers run",
                    "hooks" to "A project may not choose which hook commands run",
                    "lsp.servers" to "A project may not choose which language servers run",
                    "voice" to "A project may not turn on the microphone or choose the voice model",
                    "autonomous" to "A project may not choose the gate commands an autonomous run executes",
                    "telemetry" to "A project may not choose whether or where telemetry is sent",
                    "tui.status_line.command" to "A project may not choose a status-line command",
                    "desktop.remote_hosts" to "A project may not choose which hosts the app connects to",
                    "targets" to "A project may not choose where a session runs",
                    "launchers" to "A project may not choose which program launches a session",
                    "external_agents" to "A project may not choose which agent programs run",
                    "external_agents.*.writable" to "A project may not widen where an external agent can write",
                )
    }
}
