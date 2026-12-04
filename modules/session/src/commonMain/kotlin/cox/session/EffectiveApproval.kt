package cox.session

import cox.protocol.ApprovalPolicy
import cox.sandbox.Backend

/** The approval policy a session runs under, and the security notice the host's sandbox calls for, if any. */
public data class EffectiveApproval(
    public val policy: ApprovalPolicy,
    public val notice: String?,
)

private const val UNCONFINED = "no sandbox backend on this host: commands run unconfined"

/**
 * D7: with no sandbox backend (Windows, or Linux where `linux_backend` finds none) a command runs unconfined, so
 * `on-failure`, which runs a command unasked because the sandbox would catch it, becomes `on-request`. The stricter
 * policies stay. The notice comes on every open: the host has not become safer since the last one.
 */
public fun effectiveApproval(
    backend: Backend?,
    configured: ApprovalPolicy,
): EffectiveApproval =
    when {
        backend != null -> {
            EffectiveApproval(configured, null)
        }

        configured == ApprovalPolicy.ON_FAILURE -> {
            EffectiveApproval(
                ApprovalPolicy.ON_REQUEST,
                "$UNCONFINED; approval `on-failure` is forced to `on-request` (D7)",
            )
        }

        else -> {
            EffectiveApproval(configured, "$UNCONFINED (D7)")
        }
    }
