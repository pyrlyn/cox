package cox.core

import cox.protocol.ApprovalPolicy
import cox.protocol.DecidedBy
import cox.protocol.PermissionMode
import cox.protocol.Risk
import cox.protocol.ToolCall
import cox.protocol.Why

/** A session-wide grant: later calls of [tool] whose subject starts with [subject] run without asking. */
public data class Grant(
    public val tool: String,
    public val subject: String,
)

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

/**
 * The permission decision for a tool call: allow, deny or ask. A pure function of the call, the mode, the
 * approval policy and the grants of the session.
 *
 * The rule lists (`allow`, `ask`, `deny`) and the sandbox cells of the approval matrix join with the tools they
 * judge; until then no call runs confined, so an exec call always asks.
 */
public object Permission {
    private const val PLAN_ONLY_READS = "plan mode: only read-only tools run; describe the change instead"
    private const val PREFIX_WILDCARD = '*'

    // Other harnesses' tool names, mapped onto the tools that do the same work here. A grant or a rule written
    // for one name must hold when the same action arrives under another.
    private val ALIASES =
        mapOf(
            "project" to "bash",
            "rename_symbol" to "edit",
            "webfetch" to "web_fetch",
            "websearch" to "web_search",
            "multiedit" to "edit",
            "notebookedit" to "edit",
            "cloudagent" to "cloud_agent",
        )

    /** The verdict for [call]. */
    public fun decide(
        call: ToolCall,
        mode: PermissionMode,
        policy: ApprovalPolicy,
        grants: List<Grant>,
    ): Outcome =
        when {
            mode == PermissionMode.BYPASS -> {
                Outcome.Allow(DecidedBy.POLICY)
            }

            mode == PermissionMode.PLAN -> {
                if (call.risk == Risk.READ_ONLY) {
                    Outcome.Allow(DecidedBy.POLICY)
                } else {
                    Outcome.Deny(PLAN_ONLY_READS, DecidedBy.POLICY)
                }
            }

            granted(call, grants) -> {
                Outcome.Allow(DecidedBy.SESSION)
            }

            else -> {
                asked(call.risk, mode, policy)
            }
        }

    // What the risk and the approval policy ask for, when no mode and no grant settled it.
    private fun asked(
        risk: Risk,
        mode: PermissionMode,
        policy: ApprovalPolicy,
    ): Outcome {
        val why =
            when {
                risk == Risk.READ_ONLY -> null
                policy == ApprovalPolicy.UNTRUSTED -> Why.Policy(policy)
                risk == Risk.WRITE && mode == PermissionMode.AUTO -> null
                else -> Why.Risk(risk)
            }
        return when {
            why == null -> {
                Outcome.Allow(DecidedBy.POLICY)
            }

            // A policy that never asks turns every question into a refusal.
            policy == ApprovalPolicy.NEVER -> {
                Outcome.Deny("${whyText(why)} and the approval policy is `never`", DecidedBy.POLICY)
            }

            else -> {
                Outcome.Ask(why)
            }
        }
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
        val mine = grants.filter { toolMatches(canonicalTool(it.tool), call.name) }.map { it.subject }
        val segments = call.segments ?: return mine.any { wordPrefix(it, call.subject) }
        val everyCommand =
            !segments.opaque &&
                segments.commands.isNotEmpty() &&
                segments.commands.all { command -> mine.any { wordPrefix(it, command) } }
        return call.subject in mine || everyCommand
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

    /** The name rules and grants know a tool by: lower case, with other harnesses' names mapped onto ours. */
    public fun canonicalTool(name: String): String {
        val lower = name.trim().lowercase()
        return ALIASES[lower] ?: lower
    }

    // `subject` is `prefix` alone or `prefix` followed by whitespace: `npm run test` covers
    // `npm run test -- --watch` and not `npm run tests`, and an empty grant covers nothing but an empty subject.
    private fun wordPrefix(
        prefix: String,
        subject: String,
    ): Boolean {
        if (!subject.startsWith(prefix)) return false
        val rest = subject.substring(prefix.length)
        return rest.isEmpty() || rest.first().isWhitespace()
    }

    // `mcp__server__*` matches by prefix; everything else by canonical name.
    private fun toolMatches(
        ruleTool: String,
        callTool: String,
    ): Boolean {
        val call = canonicalTool(callTool)
        return if (ruleTool.endsWith(PREFIX_WILDCARD)) call.startsWith(ruleTool.dropLast(1)) else ruleTool == call
    }
}
