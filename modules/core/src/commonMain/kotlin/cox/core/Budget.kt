package cox.core

import cox.protocol.Tier

/** The session spend cap, as a pure decision. */
public object Budget {
    /** What to do before the next provider call. */
    public enum class Decision {
        /** Under the cap. */
        PROCEED,

        /** The warning share of the cap was crossed: say so once, then go on. */
        WARN,

        /** At or over the cap: the turn stops. */
        STOP,
    }

    /**
     * [spent] is what the session has spent so far, [cap] the most it may; both USD. A cap of zero or less stops
     * every call: a session with no budget makes none.
     */
    public fun decide(
        spent: Double,
        cap: Double,
        warnAt: Double,
        alreadyWarned: Boolean,
    ): Decision =
        when {
            cap.isNaN() || spent.isNaN() || cap <= 0.0 || spent >= cap -> Decision.STOP
            !alreadyWarned && spent >= warnAt * cap -> Decision.WARN
            else -> Decision.PROCEED
        }

    /** Whether a call on [tier] counts against the cap. */
    public fun counts(
        tier: Tier,
        cheapCounts: Boolean,
    ): Boolean = cheapCounts || tier != Tier.CHEAP
}
