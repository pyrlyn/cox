package cox.protocol

// The configuration the core loop reads. These types are the contract; loading, layering and validation belong to
// the config module, which fills them from files, the environment and flags. Every default below is the value of
// the shipped default config.

/** The effective configuration of a session. */
public data class Config(
    /** Loop limits and the workspace. */
    public val core: CoreConfig = CoreConfig(),
    /** The three routing tiers. */
    public val tiers: Tiers = Tiers(),
    /** Which tier each job runs on. */
    public val jobs: Jobs = Jobs(),
    /** The permission mode and approval policy a session starts with. */
    public val permissions: PermissionsConfig = PermissionsConfig(),
    /** Spending caps. */
    public val budget: BudgetConfig = BudgetConfig(),
    /** The provider sections tiers refer to by name. */
    public val providers: Providers = Providers(),
)

/** Loop limits and the workspace. */
public data class CoreConfig(
    /** Provider calls one user turn may make before it stops. */
    public val maxTurns: Int = DEFAULT_MAX_TURNS,
    /** Tool calls of one batch that may run at once. */
    public val parallelTools: Int = DEFAULT_PARALLEL_TOOLS,
    /** The roots a tool's path must stay under; empty means the session's working directory. */
    public val workspaceRoots: List<String> = emptyList(),
) {
    public companion object {
        public const val DEFAULT_MAX_TURNS: Int = 200
        public const val DEFAULT_PARALLEL_TOOLS: Int = 4
    }
}

/** One routing tier: the provider section and model it sends to, and how. */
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

/** The permission mode and approval policy a session starts with. */
public data class PermissionsConfig(
    public val mode: PermissionMode = PermissionMode.DEFAULT,
    public val approval: ApprovalPolicy = ApprovalPolicy.ON_REQUEST,
)

/** Spending caps. */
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
public data class ProviderModel(
    /** The model's id on the wire. */
    public val id: String,
    /** Its context window in tokens; 0 when the section does not say. */
    public val contextWindow: Int = 0,
    /** The effort levels it accepts; empty means any. */
    public val efforts: List<Effort> = emptyList(),
)

/** One provider section, as far as routing reads it. */
public data class ProviderSection(
    /** The model every tier pointed at this section sends, when not empty. */
    public val model: String = "",
    /** The models the section lists. */
    public val models: List<ProviderModel> = emptyList(),
)

/** The provider sections, by name. */
public data class Providers(
    /** Every section: the built-in ones and any OpenAI-compatible section the user added. */
    public val sections: Map<String, ProviderSection> = emptyMap(),
    /** Sections served by a plugin; a name here wins over a built-in section of the same name. */
    public val abi: Set<String> = emptySet(),
) {
    /** The models the section [name] lists; empty for a section that does not exist. */
    public fun modelsFor(name: String): List<ProviderModel> = sections[name]?.models.orEmpty()

    public companion object {
        public const val ANTHROPIC: String = "anthropic"
        public const val OPENAI: String = "openai"
        public const val LOCAL: String = "local"
        public const val LMSTUDIO: String = "lmstudio"
        public const val TYPESAFE: String = "typesafe"
    }
}
