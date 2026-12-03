package cox.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Who decided an approval. */
@Serializable
public enum class DecidedBy {
    /** The user answered the approval prompt. */
    @SerialName("user")
    USER,

    /** An allow, deny or ask rule matched. */
    @SerialName("rule")
    RULE,

    /** A session-wide grant from earlier in the session matched. */
    @SerialName("session")
    SESSION,

    /** The permission mode or approval policy decided without a rule. */
    @SerialName("policy")
    POLICY,

    /** A pre-tool-use hook decided. */
    @SerialName("hook")
    HOOK,
}

/** How risky a tool call is, independent of what it does. */
@Serializable
public enum class Risk {
    /** Cannot change anything the model is not already shown. */
    @SerialName("read_only")
    READ_ONLY,

    /** Writes inside the workspace. */
    @SerialName("write")
    WRITE,

    /** Runs a process. */
    @SerialName("exec")
    EXEC,

    /** Can destroy data or affect more than the immediate subject. */
    @SerialName("destructive")
    DESTRUCTIVE,
}

/** Whether a tool may run alongside other calls in the same batch. */
@Serializable
public enum class Concurrency {
    /** May run in parallel with other parallel calls. */
    @SerialName("parallel")
    PARALLEL,

    /** Must run alone; other calls in the batch wait. */
    @SerialName("exclusive")
    EXCLUSIVE,
}

/**
 * A routing tier: a job maps to a tier, a tier maps to a model.
 *
 * Declared cheapest first and compared by that order, so every "never route up" rule uses one ordering.
 */
@Serializable
public enum class Tier {
    /** Haiku-class or local; mechanical work, never the main coding turn. */
    @SerialName("cheap")
    CHEAP,

    /** The main coding turn. */
    @SerialName("code")
    CODE,

    /** The deepest tier; only on explicit request, always confirmed. */
    @SerialName("think")
    THINK,
}

/**
 * Reasoning effort passed to the provider.
 *
 * Declared `LOW < MEDIUM < HIGH < XHIGH` so the router can clamp a tier's effort to the greatest level a model
 * supports. The four levels are the model catalog's own, so a catalog row maps without loss.
 */
@Serializable
public enum class Effort {
    /** Cheapest and fastest. */
    @SerialName("low")
    LOW,

    /** Between low and high. */
    @SerialName("medium")
    MEDIUM,

    /** The default for the code and think tiers. */
    @SerialName("high")
    HIGH,

    /** Chosen by the user for a large refactor. */
    @SerialName("xhigh")
    XHIGH,
    ;

    /** The lowercase name the config, the wire and `/effort` share. */
    public val wireName: String
        get() = serializer().descriptor.getElementName(ordinal)

    public companion object {
        /** The inverse of [wireName]; anything else is `null`. */
        public fun parse(name: String): Effort? = entries.firstOrNull { it.wireName == name }
    }
}

/** Extended or adaptive thinking mode for a request. */
@Serializable
public enum class Thinking {
    /** No thinking block requested. */
    @SerialName("off")
    OFF,

    /** The provider decides whether and how much to think. */
    @SerialName("adaptive")
    ADAPTIVE,
}

/** Severity of a notice. */
@Serializable
public enum class Level {
    /** Informational; no action needed. */
    @SerialName("info")
    INFO,

    /** Something degraded but the turn continued. */
    @SerialName("warn")
    WARN,

    /** A budget threshold was crossed. */
    @SerialName("budget")
    BUDGET,

    /** A trust-boundary guard fired. */
    @SerialName("security")
    SECURITY,
}

/** What a checkpoint row holds for one path. */
@Serializable
public enum class CheckpointKind {
    /** The pre-image of a file that was changed. */
    @SerialName("pre")
    PRE,

    /** The file did not exist before the call. */
    @SerialName("created")
    CREATED,

    /** The file existed before the call and is gone after it. */
    @SerialName("deleted")
    DELETED,

    /** A user turn started; nothing archived. */
    @SerialName("turn")
    TURN,
}

/**
 * The permission mode.
 *
 * The constructor argument is how much the mode lets through without asking; keeping the ranking here gives
 * every comparison one definition of the order.
 */
@Serializable
public enum class PermissionMode(
    private val rank: Int,
) {
    /** Rules and risk decide as usual. */
    @SerialName("default")
    DEFAULT(1),

    /** Only read-only calls are allowed; everything else is denied without asking. */
    @SerialName("plan")
    PLAN(0),

    /** Writes are allowed automatically; exec and destructive calls still ask. */
    @SerialName("auto")
    AUTO(2),

    /** Everything is allowed; flag-only, with a banner. */
    @SerialName("bypass")
    BYPASS(3),
    ;

    /** How much the mode lets through without asking: `PLAN < DEFAULT < AUTO < BYPASS`. */
    public fun breadth(): Int = rank
}

/**
 * A named preset over the permission mode and the main tier only. It never filters tools, so the cache prefix
 * stays byte-stable, and it only narrows the permission mode.
 */
@Serializable
public enum class Mode {
    /** The configured permission mode and main tier, unchanged. */
    @SerialName("editor")
    EDITOR,

    /** Plan mode (read-only tools) and the think tier, confirmed. */
    @SerialName("architect")
    ARCHITECT,
}

/**
 * The approval policy.
 *
 * The constructor argument is how much the policy lets run without asking, so the project-config guard and the
 * engine share one ordering.
 */
@Serializable
public enum class ApprovalPolicy(
    private val rank: Int,
) {
    /** Anything not covered by an allow rule asks. */
    @SerialName("untrusted")
    UNTRUSTED(1),

    /** The default: risk-based asking. */
    @SerialName("on-request")
    ON_REQUEST(2),

    /** Exec runs sandboxed without asking; asks only if the sandbox denies. */
    @SerialName("on-failure")
    ON_FAILURE(3),

    /** Any ask becomes a deny (the headless default). */
    @SerialName("never")
    NEVER(0),
    ;

    /** How much the policy lets run without asking: `NEVER < UNTRUSTED < ON_REQUEST < ON_FAILURE`. */
    public fun looseness(): Int = rank

    /** The name `permissions.approval` takes in a config file. */
    public val wireName: String
        get() = serializer().descriptor.getElementName(ordinal)
}

/** Why a compaction happened. */
@Serializable
public enum class CompactReason {
    /** Inside a turn, before a call whose request would exceed the compaction threshold. */
    @SerialName("pre-call")
    PRE_CALL,

    /** At the next turn's start, from the last call's reported usage. */
    @SerialName("post-turn")
    POST_TURN,

    /** `/compact` or an explicit compact submission. */
    @SerialName("manual")
    MANUAL,

    /** The provider rejected a request as too long; the call retries once. */
    @SerialName("context-too-long")
    CONTEXT_TOO_LONG,
}

/** Why the repo map was built: the only three moments it is. */
@Serializable
public enum class RepoMapReason {
    /** Before the first request of a session. */
    @SerialName("session_start")
    SESSION_START,

    /** A refresh produced different bytes. */
    @SerialName("refresh")
    REFRESH,

    /** Compaction rebuilt it with the prefix it already restarts. */
    @SerialName("compaction")
    COMPACTION,
}

/**
 * Which hook trigger point fired, following Claude Code's hook protocol.
 *
 * [hookName] is Claude Code's name for the event, used as the config key and as `hook_event_name`.
 */
@Serializable
public enum class HookEvent(
    public val hookName: String,
) {
    /** Before the user's text is added to history; may block or rewrite it. */
    @SerialName("user_prompt_submit")
    USER_PROMPT_SUBMIT("UserPromptSubmit"),

    /** Before a tool call runs; may block it or modify its input. */
    @SerialName("pre_tool_use")
    PRE_TOOL_USE("PreToolUse"),

    /** After a tool call succeeds. */
    @SerialName("post_tool_use")
    POST_TOOL_USE("PostToolUse"),

    /** After a tool call fails. */
    @SerialName("post_tool_use_failure")
    POST_TOOL_USE_FAILURE("PostToolUseFailure"),

    /** After a turn finishes normally. */
    @SerialName("stop")
    STOP("Stop"),

    /** Before compaction runs; may block it. */
    @SerialName("pre_compact")
    PRE_COMPACT("PreCompact"),

    /** After compaction runs. */
    @SerialName("post_compact")
    POST_COMPACT("PostCompact"),

    /** A session opened. */
    @SerialName("session_start")
    SESSION_START("SessionStart"),

    /** A session closed. */
    @SerialName("session_end")
    SESSION_END("SessionEnd"),

    /** The engine escalated a call to the user. */
    @SerialName("permission_request")
    PERMISSION_REQUEST("PermissionRequest"),

    /** A subagent started. */
    @SerialName("subagent_start")
    SUBAGENT_START("SubagentStart"),

    /** A subagent finished. */
    @SerialName("subagent_stop")
    SUBAGENT_STOP("SubagentStop"),

    /** A notice was shown. */
    @SerialName("notification")
    NOTIFICATION("Notification"),
}
