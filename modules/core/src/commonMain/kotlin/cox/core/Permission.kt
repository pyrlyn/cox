package cox.core

import cox.protocol.ApprovalPolicy
import cox.protocol.CoreError
import cox.protocol.DecidedBy
import cox.protocol.PermissionMode
import cox.protocol.PermissionsConfig
import cox.protocol.Risk
import cox.protocol.SandboxMode
import cox.protocol.ToolCall
import cox.protocol.Why
import cox.protocol.debugQuote

/** What the permission decision concluded for one call. */
public sealed interface Outcome {
    /** Run it. */
    public data class Allow(
        public val by: DecidedBy,
    ) : Outcome

    /** Refuse it; the model reads [reason]. */
    public data class Deny(
        public val reason: String,
        public val by: DecidedBy,
    ) : Outcome

    /** The user decides. */
    public data class Ask(
        public val why: Why,
    ) : Outcome
}

/** A permission rule that does not parse: a configuration error, never a guard skipped in silence. */
public class PermissionConfigException(
    /** The key of the rule list and what is wrong with the rule. */
    public val error: CoreError.Config,
) : IllegalArgumentException(error.describe())

/**
 * The single place a tool call is allowed, denied or escalated. The `allow`, `ask` and `deny` rules compile once
 * from the configuration; [decide] is then a pure function of the call, the mode, the approval policy, the sandbox
 * mode and the grants of the session. A tool never judges its own permission.
 */
public class Permission private constructor(
    private val deny: List<Rule>,
    private val allow: List<Rule>,
    private val ask: List<Rule>,
    private val home: String?,
    private val cwd: String,
) {
    private val readPaths = ReadPathGuard(deny, home, cwd)

    /**
     * The verdict for [call], in this order: deny rules, the read path denies for a read-only call, the cloud
     * agent's own path, `bypass`, `plan`, allow rules, ask rules, session grants, the `untrusted` policy, and
     * last the risk with the exec cell of [ExecPath]. A policy of `never` turns a question into a refusal.
     *
     * Deny and ask rules need one hit, on the whole line or any of its commands; an allow rule or a grant must
     * cover every command, and never an opaque line by a prefix.
     */
    public fun decide(
        call: ToolCall,
        mode: PermissionMode,
        policy: ApprovalPolicy,
        sandbox: SandboxMode,
        grants: List<Grant>,
    ): Outcome {
        val denied = deny.firstHit(call) ?: if (call.risk == Risk.READ_ONLY) readPaths.denied(call) else null
        return when {
            denied != null -> Outcome.Deny("denied by rule $denied", DecidedBy.RULE)
            RuleText.toolMatches(CloudAgent.NAME, call.name) -> CloudAgent.decide(allow, call, mode, policy)
            mode == PermissionMode.BYPASS -> Outcome.Allow(DecidedBy.POLICY)
            mode == PermissionMode.PLAN && call.risk == Risk.READ_ONLY -> Outcome.Allow(DecidedBy.POLICY)
            mode == PermissionMode.PLAN -> Outcome.Deny(PLAN_ONLY_READS, DecidedBy.POLICY)
            allowed(call) -> Outcome.Allow(DecidedBy.RULE)
            else -> unsettled(call, mode, policy, sandbox, grants)
        }
    }

    /**
     * The `permissions.allow` rules an allow-for-session answer to [call] may be saved as: one `Bash(<command>:*)`
     * per command of a split line, the same commands [grantsFor] records. Empty when saving would widen trust
     * beyond what the user saw: a tool other than the shell, an opaque or unsplit line, a denied line, or a
     * command whose rule would not read back as the same prefix. All or nothing.
     */
    public fun persistableAllowRules(call: ToolCall): List<String> {
        val segments = call.segments
        val eligible =
            canonicalTool(call.name) == SHELL &&
                segments != null &&
                !segments.opaque &&
                segments.commands.isNotEmpty() &&
                deny.firstHit(call) == null &&
                readPaths.denied(call) == null
        val commands = if (eligible) segments.commands else emptyList()
        return if (commands.all(::readsBack)) commands.map { "Bash($it:*)" }.distinct() else emptyList()
    }

    private fun readsBack(command: String): Boolean =
        command.isNotEmpty() &&
            RuleText.trim(command) == command &&
            command.none { it.isISOControl() } &&
            try {
                Rule.parse("Bash($command:*)", home, cwd).matches(SHELL, command)
            } catch (_: RuleException) {
                false
            }

    private fun allowed(call: ToolCall): Boolean =
        covered(
            call,
            line = { line -> allow.any { it.matchesLine(call.name, line) } },
            each = { command -> allow.any { it.matches(call.name, command) } },
        )

    private fun unsettled(
        call: ToolCall,
        mode: PermissionMode,
        policy: ApprovalPolicy,
        sandbox: SandboxMode,
        grants: List<Grant>,
    ): Outcome {
        val rule = ask.firstHit(call)
        return when {
            rule != null -> verdict(Why.RuleAsk(rule), policy)
            granted(call, grants) -> Outcome.Allow(DecidedBy.SESSION)
            policy == ApprovalPolicy.UNTRUSTED && call.risk != Risk.READ_ONLY -> verdict(Why.Policy(policy), policy)
            else -> verdict(byRisk(call.risk, mode, policy, confinement(call, sandbox)), policy)
        }
    }

    // `on-failure` trusts the sandbox, so it must not skip the question for a call that never runs in it.
    private fun confinement(
        call: ToolCall,
        sandbox: SandboxMode,
    ): SandboxMode = if (canonicalTool(call.name) in UNCONFINED) SandboxMode.DANGER_FULL_ACCESS else sandbox

    public companion object {
        private const val PLAN_ONLY_READS = "plan mode: only read-only tools run; describe the change instead"
        private const val SHELL = "bash"
        private const val WEB_FETCH = "web_fetch"

        // Exec calls that cox makes itself, outside the sandbox.
        private val UNCONFINED = setOf(WEB_FETCH)

        // Other harnesses' tool names, mapped onto the tools that do the same work here. A grant or a rule written
        // for one name must hold when the same action arrives under another: `project` runs a shell command and
        // `rename_symbol` rewrites files.
        private val ALIASES =
            mapOf(
                "project" to SHELL,
                "rename_symbol" to "edit",
                "webfetch" to WEB_FETCH,
                "websearch" to "web_search",
                "multiedit" to "edit",
                "notebookedit" to "edit",
                "cloudagent" to CloudAgent.NAME,
            )

        /**
         * Compiles the rule lists of [config]. [home] expands `~/` in path rules; [cwd] anchors relative ones and
         * the relative paths a command names. A rule that does not parse throws [PermissionConfigException].
         */
        public fun compile(
            config: PermissionsConfig,
            home: String?,
            cwd: String,
        ): Permission {
            fun rules(
                key: String,
                texts: List<String>,
            ): List<Rule> =
                texts.map { text ->
                    try {
                        Rule.parse(text, home, cwd)
                    } catch (error: RuleException) {
                        val message = "${debugQuote(text)}: ${error.message}"
                        throw PermissionConfigException(CoreError.Config("permissions.$key", message))
                    }
                }
            return Permission(
                rules("deny", config.deny),
                rules("allow", config.allow),
                rules("ask", config.ask),
                home,
                cwd,
            )
        }

        /**
         * Whether a grant covers [call]. A call with one subject is covered by a grant that is a word-boundary
         * prefix of it. A split command line is covered when a grant equals the whole line, or, unless the split
         * cannot vouch for the line, when every one of its commands is covered.
         */
        public fun granted(
            call: ToolCall,
            grants: List<Grant>,
        ): Boolean {
            val mine = grants.filter { RuleText.toolMatches(canonicalTool(it.tool), call.name) }.map { it.subject }
            return covered(
                call,
                line = { line -> line in mine },
                each = { command -> mine.any { RuleText.wordPrefix(it, command) } },
            )
        }

        /**
         * The grants an allow-for-session answer to [call] records: one per command of a split line, so approving
         * `git status && npm test` later covers `npm test` alone and never `npm test; rm -rf ~`. A line the split
         * cannot vouch for, and a call with one subject, record the whole subject.
         */
        public fun grantsFor(call: ToolCall): List<Grant> {
            val segments = call.segments
            return if (segments != null && !segments.opaque && segments.commands.isNotEmpty()) {
                segments.commands.map { Grant(call.name, it) }
            } else {
                listOf(Grant(call.name, call.subject))
            }
        }

        /** One line for a denial reason or a notice. */
        public fun whyText(why: Why): String =
            when (why) {
                is Why.RuleAsk -> "rule ${why.rule} requires approval"
                is Why.Risk -> "${why.risk.titleName()} calls require approval"
                is Why.SandboxDenied -> "the sandbox denied it: ${why.detail}"
                is Why.Policy -> "approval policy ${why.policy.titleName()} requires approval"
            }

        /** The mode a surface's cycle key moves to. Bypass is never cycled into, only left. */
        public fun nextMode(mode: PermissionMode): PermissionMode =
            when (mode) {
                PermissionMode.DEFAULT -> PermissionMode.PLAN
                PermissionMode.PLAN -> PermissionMode.AUTO
                PermissionMode.AUTO, PermissionMode.BYPASS -> PermissionMode.DEFAULT
            }

        /** The narrower of two modes: a preset may tighten what the config allows, never widen it. */
        public fun narrower(
            first: PermissionMode,
            second: PermissionMode,
        ): PermissionMode = if (first.breadth() <= second.breadth()) first else second

        /** The name rules and grants know a tool by: ASCII lower case, with other harnesses' names mapped onto ours. */
        public fun canonicalTool(name: String): String {
            val lower = RuleText.asciiLowercase(RuleText.trim(name))
            return ALIASES[lower] ?: lower
        }

        // No answer is the default allow; a question nobody may answer under `never` is a refusal.
        internal fun verdict(
            why: Why?,
            policy: ApprovalPolicy,
        ): Outcome =
            when {
                why == null -> {
                    Outcome.Allow(DecidedBy.POLICY)
                }

                policy == ApprovalPolicy.NEVER -> {
                    Outcome.Deny("${whyText(why)} and the approval policy is `never`", DecidedBy.POLICY)
                }

                else -> {
                    Outcome.Ask(why)
                }
            }
    }
}
