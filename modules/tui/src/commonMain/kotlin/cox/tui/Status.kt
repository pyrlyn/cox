package cox.tui

import cox.protocol.ContextBreakdown
import cox.protocol.Effort
import cox.protocol.SandboxMode
import cox.protocol.Tier

/** What the status line shows, filled from `TurnStarted`, `Usage` and `ContextBreakdown`. */
public class Status(
    public var sandbox: SandboxMode,
) {
    public var model: String = ""
    public var tier: Tier? = null
    public var contextTokens: Int = 0

    /** What `ctx N%` is a share of: the window the last breakdown named, a guess until one does. */
    public var contextWindow: Int = DEFAULT_WINDOW

    /** The last request's split, which `/context` draws. */
    public var context: ContextBreakdown? = null
    public var costUsd: Double = 0.0
    public var busy: Boolean = false

    /** The last call's cache share, 0 to 1. */
    public var cacheRatio: Double = 0.0

    /** The session's spend cap in USD, which `$` names the spend over. */
    public var budgetCapUsd: Double = DEFAULT_CAP_USD

    /** The share of the cap past which the cost segment warns. */
    public var budgetWarnAt: Double = DEFAULT_WARN_AT
    public var effort: Effort? = null

    /**
     * The context `ctx N%` counts: the last call's reported context, else the core's estimate for the request about
     * to go out, the same rule as the desktop meter's.
     */
    public fun contextUsed(): Int = if (contextTokens == 0) context?.total ?: 0 else contextTokens

    public companion object {
        public const val DEFAULT_WINDOW: Int = 200_000
        public const val DEFAULT_CAP_USD: Double = 5.0
        public const val DEFAULT_WARN_AT: Double = 0.8
    }
}
