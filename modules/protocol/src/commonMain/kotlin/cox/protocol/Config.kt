package cox.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.JsonElement

// The configuration the core loop reads. These types are the contract; loading, layering and validation belong to
// the config module, which fills them from files, the environment and flags. Every default below is the value of
// the shipped default config.

/** The effective configuration of a session. */
@Serializable
public data class Config(
    /** Loop limits and the workspace. */
    public val core: CoreConfig = CoreConfig(),
    /** The three routing tiers. */
    public val tiers: Tiers = Tiers(),
    /** Which tier each job runs on. */
    public val jobs: Jobs = Jobs(),
    /** The permission mode and approval policy a session starts with. */
    public val permissions: PermissionsConfig = PermissionsConfig(),
    /** How far a command the model runs may reach. */
    public val sandbox: SandboxConfig = SandboxConfig(),
    /** Spending caps. */
    public val budget: BudgetConfig = BudgetConfig(),
    /** MCP servers and how they are connected. */
    public val mcp: McpConfig = McpConfig(),
    /** Named run targets. */
    public val targets: Map<String, TargetConfig> = emptyMap(),
    /** The launcher programs of run targets. */
    public val launchers: LaunchersConfig = LaunchersConfig(),
    /** What the command line reads of the desktop app's settings. */
    public val desktop: DesktopConfig = DesktopConfig(),
    /** How the system prompt is filled. */
    public val context: ContextConfig = ContextConfig(),
    /** What a session keeps across runs. */
    public val memory: MemoryConfig = MemoryConfig(),
    /** The user's hook commands and how long one may run. */
    public val hooks: HooksConfig = HooksConfig(),
    /** `[plugins]`: whether plugins load, each plugin's own table and who answers the decision points. */
    public val plugins: PluginsConfig = PluginsConfig(),
    /** `[telemetry]`: whether and where a session's spans are exported. */
    public val telemetry: TelemetryConfig = TelemetryConfig(),
    /** The provider sections tiers refer to by name; a table of named sections, so the config module fills it. */
    @Transient
    public val providers: Providers = Providers(),
)

/** Loop limits and the workspace. */
@Serializable
public data class CoreConfig(
    /** Provider calls one user turn may make before it stops. */
    public val maxTurns: Int = DEFAULT_MAX_TURNS,
    /** Tool calls of one batch that may run at once. */
    public val parallelTools: Int = DEFAULT_PARALLEL_TOOLS,
    /** Subagents of one session that may run at once. */
    public val maxConcurrentSubagents: Int = DEFAULT_MAX_CONCURRENT_SUBAGENTS,
    /** The roots a tool's path must stay under; empty means the session's working directory. */
    public val workspaceRoots: List<String> = emptyList(),
) {
    public companion object {
        public const val DEFAULT_MAX_TURNS: Int = 200
        public const val DEFAULT_PARALLEL_TOOLS: Int = 4
        public const val DEFAULT_MAX_CONCURRENT_SUBAGENTS: Int = 8
    }
}

/** `[hooks]`: the fixed keys, and every `[[hooks.<Event>]]` array by its Claude Code event name. */
@Serializable
public data class HooksConfig(
    /** Seconds one hook process may run before it counts as failed; a hook's own `timeout_s` wins. */
    public val timeoutS: Int = DEFAULT_TIMEOUT_S,
    /** A hook that crashes, times out or has a broken matcher is warned about and skipped. */
    public val failOpen: Boolean = true,
    /** `false` runs no hook at all. */
    public val enabled: Boolean = true,
    /** The hooks by event name (`PreToolUse`, ...); the event is the TOML key, so the config module fills it. */
    @Transient
    public val events: Map<String, List<HookConfig>> = emptyMap(),
) {
    public companion object {
        public const val DEFAULT_TIMEOUT_S: Int = 60
    }
}

/** One `[[hooks.<Event>]]` entry. */
@Serializable
public data class HookConfig(
    /** The tool names it runs for: absent, empty or `*` is every tool, a plain word one tool, anything else a regex. */
    public val matcher: String? = null,
    /** The shell line, the prompt text or the URL, by [kind]. */
    public val command: String,
    /** This hook's own deadline in seconds; `null` takes [HooksConfig.timeoutS]. */
    public val timeoutS: Int? = null,
    public val kind: HookKind = HookKind.COMMAND,
)

/** What a hook entry's [HookConfig.command] holds. */
@Serializable
public enum class HookKind {
    @SerialName("command")
    COMMAND,

    @SerialName("prompt")
    PROMPT,

    @SerialName("http")
    HTTP,
}

/** `[plugins]`. Only a plugin granted for its exact package loads, whatever this says. */
@Serializable
public data class PluginsConfig(
    /** `false` loads no plugin at all. */
    public val enabled: Boolean = true,
    /** `[plugins.decide]`: which plugin answers each decision point. */
    public val decide: DecideConfig = DecideConfig(),
    /**
     * Every `[plugins.<id>]` table by plugin id, handed unchanged to that plugin's `cox_init`; the plugin checks its
     * own table. The id is the TOML key, so the config module fills it.
     */
    @Transient
    public val entries: Map<String, JsonElement> = emptyMap(),
)

/**
 * `[plugins.decide]`: one plugin per decision point. A point with no plugin is off, so nothing leaves the machine for
 * it. Each budget is in milliseconds; a later answer is ignored.
 */
@Serializable
public data class DecideConfig(
    /** The plugin that answers `route`: a main turn's tier, only down. */
    public val route: String? = null,
    /** Advice with a confidence below this, or none, is not followed. */
    public val minConfidence: Double = DEFAULT_MIN_CONFIDENCE,
    public val routeMs: Long = DEFAULT_ROUTE_MS,
    /**
     * `route` offers `cheap` only when a turn on it is predicted to cost at most `1 - route_margin` of the same turn
     * on `code`: a switch gives up the code tier's warm cache.
     */
    public val routeMargin: Double = DEFAULT_ROUTE_MARGIN,
    /** The plugin that answers `risk`: a tool call's risk, only up. */
    public val risk: String? = null,
    public val riskMs: Long = DEFAULT_RISK_MS,
    /** The plugin that answers `approve_hint`: a caution note, never "looks safe". */
    public val approveHint: String? = null,
    public val approveHintMs: Long = DEFAULT_APPROVE_HINT_MS,
    /** The plugin that answers `compact`: compact now, only earlier. */
    public val compact: String? = null,
    public val compactMs: Long = DEFAULT_COMPACT_MS,
    /** The plugin that answers `rank`: reorder or filter `tool_search` hits, never add. */
    public val rank: String? = null,
    public val rankMs: Long = DEFAULT_RANK_MS,
    /** The plugin that answers `salience`: a score per extracted memory item. */
    public val salience: String? = null,
    public val salienceMs: Long = DEFAULT_SALIENCE_MS,
) {
    public companion object {
        /** A tier choice is a high-stakes answer. */
        public const val DEFAULT_MIN_CONFIDENCE: Double = 0.6
        public const val DEFAULT_ROUTE_MS: Long = 300
        public const val DEFAULT_ROUTE_MARGIN: Double = 0.15
        public const val DEFAULT_RISK_MS: Long = 200
        public const val DEFAULT_APPROVE_HINT_MS: Long = 200
        public const val DEFAULT_COMPACT_MS: Long = 500
        public const val DEFAULT_RANK_MS: Long = 300
        public const val DEFAULT_SALIENCE_MS: Long = 300
    }
}

/** The part of `[context]` a session reads when it opens. */
@Serializable
public data class ContextConfig(
    /** The instruction files that fit in this many tokens join the system prompt; the rest drop with a notice. */
    public val instructionBudgetTokens: Int = DEFAULT_INSTRUCTION_BUDGET_TOKENS,
    /** The memory index entries that fit in this many tokens join the system prompt; `0` leaves the index out. */
    public val memoryBudgetTokens: Int = DEFAULT_MEMORY_BUDGET_TOKENS,
    /** A tool result over this many bytes is cut to its first and last lines; the archive keeps it whole. */
    public val toolOutputVisibleBytes: Int = DEFAULT_TOOL_OUTPUT_VISIBLE_BYTES,
    /** The first lines a cut keeps. */
    public val toolOutputHeadLines: Int = DEFAULT_TOOL_OUTPUT_HEAD_LINES,
    /** The last lines a cut keeps. */
    public val toolOutputTailLines: Int = DEFAULT_TOOL_OUTPUT_TAIL_LINES,
    /** A read repeated within this many provider calls becomes a pointer to the earlier result; 0 turns that off. */
    public val dedupWindowTurns: Int = DEFAULT_DEDUP_WINDOW_TURNS,
    /** A request over this part of the model's window has the conversation compacted first. */
    public val compactAt: Double = DEFAULT_COMPACT_AT,
    /** The newest turns, the running one included, that always reach the model as they were. */
    public val keepTurns: Int = DEFAULT_KEEP_TURNS,
    /** The turns a tool result stays whole, its own included; then a marker for its archive row may replace it. */
    public val microcompactAfterTurns: Int = DEFAULT_MICROCOMPACT_AFTER_TURNS,
    /** The repo map that joins the system prompt is at most this many tokens; `0` leaves the map out. */
    public val repomapBudgetTokens: Int = 0,
) {
    public companion object {
        public const val DEFAULT_TOOL_OUTPUT_VISIBLE_BYTES: Int = 8192
        public const val DEFAULT_TOOL_OUTPUT_HEAD_LINES: Int = 60
        public const val DEFAULT_TOOL_OUTPUT_TAIL_LINES: Int = 20
        public const val DEFAULT_DEDUP_WINDOW_TURNS: Int = 8
        public const val DEFAULT_COMPACT_AT: Double = 0.75
        public const val DEFAULT_KEEP_TURNS: Int = 2
        public const val DEFAULT_MICROCOMPACT_AFTER_TURNS: Int = 6
        public const val DEFAULT_INSTRUCTION_BUDGET_TOKENS: Int = 8000
        public const val DEFAULT_MEMORY_BUDGET_TOKENS: Int = 800
    }
}

/** The part of `[memory]` a session reads when it opens. */
@Serializable
public data class MemoryConfig(
    /** Whether the memory index joins the system prompt; the memory tools stay either way. */
    public val enabled: Boolean = true,
)

/** `[telemetry]`. Nothing leaves the machine unless [otel] is on and an endpoint is known. */
@Serializable
public data class TelemetryConfig(
    /** Whether a session's spans are exported over OTLP/HTTP. */
    public val otel: Boolean = false,
    /** The collector's base URL; empty takes OpenTelemetry's standard variables, and with none nothing is exported. */
    public val endpoint: String = "",
)

/** One routing tier: the provider section and model it sends to, and how. */
@Serializable
public data class TierConfig(
    /** The name of a provider section. */
    public val provider: String,
    /** The model sent on the wire, unless the section pins its own. */
    public val model: String,
    /** The reasoning effort asked for; clamped to what the model supports. */
    public val effort: Effort,
    /** Max output tokens. */
    public val maxTokens: Int,
    /** The thinking mode. */
    public val thinking: Thinking = Thinking.OFF,
    /** The tier runs only for a turn that confirms it. */
    public val confirm: Boolean = false,
)

/** The three tiers. */
@Serializable
public data class Tiers(
    public val cheap: TierConfig = DEFAULT_CHEAP,
    public val code: TierConfig = DEFAULT_CODE,
    public val think: TierConfig = DEFAULT_THINK,
) {
    /** The block of [tier]. */
    public operator fun get(tier: Tier): TierConfig =
        when (tier) {
            Tier.CHEAP -> cheap
            Tier.CODE -> code
            Tier.THINK -> think
        }

    public companion object {
        private const val ANTHROPIC = Providers.ANTHROPIC
        private const val CHEAP_MAX_TOKENS = 4096
        private const val CODE_MAX_TOKENS = 16_384
        private const val THINK_MAX_TOKENS = 32_768

        public val DEFAULT_CHEAP: TierConfig =
            TierConfig(ANTHROPIC, model = "claude-haiku-4-5", effort = Effort.LOW, maxTokens = CHEAP_MAX_TOKENS)
        public val DEFAULT_CODE: TierConfig =
            TierConfig(
                ANTHROPIC,
                model = "claude-sonnet-5",
                effort = Effort.HIGH,
                maxTokens = CODE_MAX_TOKENS,
                thinking = Thinking.ADAPTIVE,
            )
        public val DEFAULT_THINK: TierConfig =
            TierConfig(
                ANTHROPIC,
                model = "claude-fable-5-1",
                effort = Effort.HIGH,
                maxTokens = THINK_MAX_TOKENS,
                thinking = Thinking.ADAPTIVE,
                confirm = true,
            )
    }
}

/** Which tier each job runs on. */
@Serializable
public data class Jobs(
    public val main: Tier = Tier.CODE,
    public val plan: Tier = Tier.THINK,
    public val compact: Tier = Tier.CHEAP,
    public val title: Tier = Tier.CHEAP,
    public val summarize: Tier = Tier.CHEAP,
    public val commit: Tier = Tier.CHEAP,
    public val memory: Tier = Tier.CHEAP,
    public val explore: Tier = Tier.CHEAP,
    public val shell: Tier = Tier.CHEAP,
    public val agent: Tier = Tier.CHEAP,
    public val hook: Tier = Tier.CHEAP,
) {
    /** The tier [job] is pinned to. */
    public fun tierFor(job: Job): Tier =
        when (job) {
            Job.Main -> main

            Job.Plan -> plan

            Job.Compact -> compact

            Job.Title -> title

            Job.Summarize -> summarize

            Job.Commit -> commit

            Job.Memory -> memory

            Job.Explore -> explore

            Job.Shell -> shell

            Job.Agent -> agent

            Job.Hook -> hook

            // A plugin's tier is its own grant, resolved by the router before it reads this table. Cheap is the
            // safe answer if this is ever reached.
            is Job.Plugin -> Tier.CHEAP
        }
}

/** The permission mode, approval policy and rule lists a session starts with. */
@Serializable
public data class PermissionsConfig(
    public val mode: PermissionMode = PermissionMode.DEFAULT,
    public val approval: ApprovalPolicy = ApprovalPolicy.ON_REQUEST,
    /** Rules whose calls run without asking, in the `Tool(subject)` grammar. */
    public val allow: List<String> = emptyList(),
    /** Rules whose calls always ask. */
    public val ask: List<String> = emptyList(),
    /** Rules whose calls never run. */
    public val deny: List<String> = DEFAULT_DENY,
    /** Whether the permission rules of `.claude/settings.json` are imported. */
    public val importClaudeSettings: Boolean = true,
    /** Whether an allow-for-session answer is saved as a rule that outlives the session. */
    public val allowForSessionPersists: Boolean = false,
) {
    public companion object {
        /** What no session may do unless the user removes the rule: read private keys, wipe the disk. */
        public val DEFAULT_DENY: List<String> = listOf("Read(~/.ssh/**)", "Read(~/.aws/**)", "Bash(rm -rf /*)")
    }
}

/** Spending caps. */
@Serializable
public data class BudgetConfig(
    /** The most one session may spend, in USD. */
    public val sessionUsd: Double = DEFAULT_SESSION_USD,
    /** The share of the cap at which the session warns once. */
    public val warnAt: Double = DEFAULT_WARN_AT,
    /** Whether cheap-tier calls count against the cap. */
    public val cheapCounts: Boolean = true,
) {
    public companion object {
        public const val DEFAULT_SESSION_USD: Double = 5.0
        public const val DEFAULT_WARN_AT: Double = 0.8
    }
}

/** One model a provider section lists. */
@Serializable
public data class ProviderModel(
    /** The model's id on the wire. */
    public val id: String,
    /** Its context window in tokens; 0 when the section does not say. */
    public val contextWindow: Int = 0,
    /** The effort levels it accepts; empty means any. */
    public val efforts: List<Effort> = emptyList(),
    /** What a person calls the model; a reader shows the id when this is not set. */
    public val displayName: String? = null,
    /**
     * Whether the model takes the Chat Completions `reasoning_effort` field. Not set means not declared, and a
     * chat section then sends no effort at all: the field is opt-in per model, not per wire.
     */
    public val reasoningEffort: Boolean? = null,
    /**
     * Whether the model takes image input. Read by a chat section, where one server hosts vision and text-only
     * models: not set means not declared, and an attached image is then held back with a notice.
     */
    public val images: Boolean? = null,
)

/** Where a section's API lives and how patiently it is called. */
public data class Transport(
    /** API base URL. */
    public val baseUrl: String,
    /** The environment variable holding the key; the keyring entry `cox/<section>` is the fallback. */
    public val apiKeyEnv: String,
    /** The longest silence on an open connection, in seconds: a gap between bytes, not a cap on the whole call. */
    public val timeoutS: Int,
    /** Attempts after the first for a failure worth retrying. */
    public val maxRetries: Int,
)

/**
 * One provider section. Every section has the same shape; a key a section's wire does not read is ignored.
 */
@Serializable
public data class ProviderSection(
    /** The model every tier pointed at this section sends, when not empty. */
    public val model: String = "",
    /** The models the section lists. */
    public val models: List<ProviderModel> = emptyList(),
    /** API base URL, without the path of a call. */
    public val baseUrl: String = "",
    /** The environment variable holding the key; empty means the section needs none. */
    public val apiKeyEnv: String = "",
    /** The API shape an OpenAI-shaped section speaks: [API_RESPONSES] or [API_CHAT]. */
    public val api: String = API_CHAT,
    /** The context window of a model the section does not list; 0 means the section does not say. */
    public val contextWindow: Int = DEFAULT_CONTEXT_WINDOW,
    public val timeoutS: Int = DEFAULT_TIMEOUT_S,
    public val maxRetries: Int = DEFAULT_MAX_RETRIES,
    /** Anthropic only: the prompt cache lifetime, `5m` or `1h`. */
    public val cacheTtl: String = DEFAULT_CACHE_TTL,
    /** Anthropic only: whether to ask for the server-side model fallback. */
    public val fallbacks: Boolean = false,
    /** LM Studio only: load the model at session start when the server has it downloaded but not loaded. */
    public val load: Boolean = false,
) {
    /** The section's transport knobs as one value. */
    public fun transport(): Transport = Transport(baseUrl.trimEnd('/'), apiKeyEnv, timeoutS, maxRetries)

    public companion object {
        public const val API_RESPONSES: String = "responses"
        public const val API_CHAT: String = "chat"
        public const val DEFAULT_CONTEXT_WINDOW: Int = 32_768
        public const val DEFAULT_TIMEOUT_S: Int = 120

        /** A local model can spend minutes on the prompt before its first byte. */
        public const val LOCAL_TIMEOUT_S: Int = 600
        public const val DEFAULT_MAX_RETRIES: Int = 4
        public const val DEFAULT_CACHE_TTL: String = "5m"
    }
}

/** The provider sections, by name. */
public data class Providers(
    /** The sections the configuration names: built-in ones it changes and any OpenAI-compatible one it adds. */
    public val sections: Map<String, ProviderSection> = emptyMap(),
    /** Sections served by a plugin; a name here wins over a built-in section of the same name. */
    public val abi: Set<String> = emptySet(),
) {
    /** The models the section [name] lists; empty for a section that does not exist. */
    public fun modelsFor(name: String): List<ProviderModel> = sections[name]?.models.orEmpty()

    /** The section [name]: as configured, else as built in; `null` for a name nobody defined. */
    public fun section(name: String): ProviderSection? = sections[name] ?: BUILTIN[name]

    public companion object {
        public const val ANTHROPIC: String = "anthropic"
        public const val OPENAI: String = "openai"
        public const val LOCAL: String = "local"
        public const val LMSTUDIO: String = "lmstudio"
        public const val TYPESAFE: String = "typesafe"

        private const val TYPESAFE_TIMEOUT_S = 30
        private const val TYPESAFE_MAX_RETRIES = 2

        /** The sections cox knows without any configuration. */
        public val BUILTIN: Map<String, ProviderSection> =
            mapOf(
                ANTHROPIC to
                    ProviderSection(
                        baseUrl = "https://api.anthropic.com",
                        apiKeyEnv = "ANTHROPIC_API_KEY",
                        contextWindow = 0,
                        fallbacks = true,
                    ),
                OPENAI to
                    ProviderSection(
                        baseUrl = "https://api.openai.com/v1",
                        apiKeyEnv = "OPENAI_API_KEY",
                        api = ProviderSection.API_RESPONSES,
                        contextWindow = 0,
                    ),
                LOCAL to
                    ProviderSection(
                        model = "qwen3-coder",
                        baseUrl = "http://localhost:11434/v1",
                        timeoutS = ProviderSection.LOCAL_TIMEOUT_S,
                    ),
                LMSTUDIO to
                    ProviderSection(
                        baseUrl = "http://localhost:1234",
                        apiKeyEnv = "LM_API_TOKEN",
                        contextWindow = 0,
                        timeoutS = ProviderSection.LOCAL_TIMEOUT_S,
                    ),
                TYPESAFE to
                    ProviderSection(
                        model = "jev-latest",
                        baseUrl = "https://api.typesafe.ai",
                        apiKeyEnv = "TYPESAFE_API_KEY",
                        contextWindow = 0,
                        timeoutS = TYPESAFE_TIMEOUT_S,
                        maxRetries = TYPESAFE_MAX_RETRIES,
                    ),
            )
    }
}
