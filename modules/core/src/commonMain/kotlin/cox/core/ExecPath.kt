package cox.core

import cox.protocol.ApprovalPolicy
import cox.protocol.PermissionMode
import cox.protocol.Risk
import cox.protocol.SandboxMode
import cox.protocol.Why

/**
 * How an exec call that no rule or grant settled proceeds: one cell of the approval policy by sandbox mode table.
 * The decision and the loop's handling of a sandbox denial both read this one function, so they cannot disagree.
 */
public enum class ExecPath {
    /** Run it in the sandbox without asking; a sandbox denial then asks, and an allow reruns it unconfined. */
    CONFINED,

    /** Ask first. */
    ASK,

    /** Refuse: the policy never asks. */
    DENY,

    ;

    public companion object {
        /**
         * `on-failure` is the only policy that trusts the sandbox instead of the user, and only while there is a
         * sandbox: with full access it asks like `on-request`. `never` turns every question into a refusal.
         */
        public fun of(
            policy: ApprovalPolicy,
            sandbox: SandboxMode,
        ): ExecPath =
            when {
                policy == ApprovalPolicy.ON_FAILURE && sandbox != SandboxMode.DANGER_FULL_ACCESS -> CONFINED
                policy == ApprovalPolicy.NEVER -> DENY
                else -> ASK
            }

        /** The line a surface shows, and keeps showing, while commands run with the sandbox off. */
        public const val DANGER_FULL_ACCESS: String =
            "sandbox off (danger-full-access): shell commands run unconfined with your full access"
    }
}

/**
 * What the risk alone asks for, once no rule, grant or policy settled the call. An exec call the shell classifier
 * judged safe arrives here as read-only.
 */
internal fun byRisk(
    risk: Risk,
    mode: PermissionMode,
    policy: ApprovalPolicy,
    sandbox: SandboxMode,
): Why? =
    when {
        risk == Risk.READ_ONLY -> null
        risk == Risk.WRITE && mode == PermissionMode.AUTO -> null
        risk == Risk.EXEC && ExecPath.of(policy, sandbox) == ExecPath.CONFINED -> null
        else -> Why.Risk(risk)
    }
