package cox.pluginhost

import cox.pluginapi.Limits
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * What one plugin may use: `[limits]` from its manifest, clamped to the host's maxima as the archive clamped them
 * (`crates/cox-plugin/src/host.rs`).
 */
public class PluginLimits private constructor(
    /** The most bytes of WebAssembly memory the plugin may hold. */
    public val memoryBytes: Long,
    /** The longest any one call may run; a caller's deadline is cut to it. */
    public val callCap: Duration,
) {
    public companion object {
        public const val DEFAULT_MEMORY_MIB: UInt = 16u
        public const val MAX_MEMORY_MIB: UInt = 64u
        public const val DEFAULT_CALL_MS: UInt = 200u
        private const val BYTES_PER_MIB = 1024L * 1024

        public fun of(limits: Limits): PluginLimits {
            val mib = minOf(limits.memoryMib ?: DEFAULT_MEMORY_MIB, MAX_MEMORY_MIB)
            val callMs = limits.callMs ?: DEFAULT_CALL_MS
            return PluginLimits(mib.toLong() * BYTES_PER_MIB, callMs.toLong().milliseconds)
        }
    }
}

/**
 * Per-call deadlines as gas. kwa cannot stop a running call from another thread yet (kwa#15), so a deadline is
 * charged as WebAssembly instructions: [GAS_PER_MILLISECOND] for every millisecond of it. On the machine K7k
 * measured, kwa ran the archive's plugins at 60 to 530 thousand instructions per millisecond and a bare loop at
 * 1.6 million (k7-extensions.md, "The host on kwa (K7k)"). So no call is cut before its deadline there, and a guest
 * that never returns is stopped at about 1.25 times it; a slower machine stops it later. Host functions run outside
 * the meter.
 */
public object CallBudget {
    /** Instructions one millisecond of deadline buys. */
    public const val GAS_PER_MILLISECOND: Long = 2_000_000

    /** The gas of a call with [deadline]; at least one millisecond's, and never more than a [Long] holds. */
    public fun gas(deadline: Duration): Long {
        val milliseconds = deadline.inWholeMilliseconds.coerceAtLeast(1)
        return if (milliseconds > Long.MAX_VALUE / GAS_PER_MILLISECOND) {
            Long.MAX_VALUE
        } else {
            milliseconds * GAS_PER_MILLISECOND
        }
    }
}

/**
 * The deadlines the archive's callers gave each export (`crates/cox-plugin/src/events.rs` and
 * `crates/cox-session/src/plugin_ui.rs`), for the adapters that call them. Each is cut to the plugin's
 * [PluginLimits.callCap].
 */
public object Deadlines {
    /** `cox_render` and `cox_render_item`: a frame is waiting. */
    public val RENDER: Duration = RENDER_MS.milliseconds

    /** `cox_on_event`, one batch of events. */
    public val EVENTS: Duration = EVENTS_MS.milliseconds

    /** `cox_canvas_select`. */
    public val SELECT: Duration = SELECT_MS.milliseconds

    /** `cox_canvas`. */
    public val CANVAS: Duration = CANVAS_S.seconds

    /** `cox_command` and `cox_key`. */
    public val COMMAND: Duration = COMMAND_S.seconds
}

private const val RENDER_MS = 20
private const val EVENTS_MS = 50
private const val SELECT_MS = 500
private const val CANVAS_S = 2
private const val COMMAND_S = 5
