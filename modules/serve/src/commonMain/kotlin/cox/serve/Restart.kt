package cox.serve

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

// What the supervisor does when a worker exits. Pure, so the policy is tested without a process or a clock: the
// caller measures the uptime and reads the exit status.

/**
 * First retry delay in milliseconds: long enough for the kernel to free the dead worker's session lock, short enough
 * to go unnoticed.
 */
private const val BASE_DELAY_MS = 250

private val BASE_DELAY = BASE_DELAY_MS.milliseconds

/** Delay ceiling, so a flapping worker never waits longer than half a minute. */
private const val MAX_DELAY_SECONDS = 30

private val MAX_DELAY = MAX_DELAY_SECONDS.seconds

/** A worker that fails this many times in a row is not coming back by itself; only an explicit open starts over. */
private const val MAX_FAILURES = 5

/** A worker that lived this long was healthy, so its next crash is a new incident and not part of a crash loop. */
private const val HEALTHY_SECONDS = 30

private val HEALTHY_UPTIME = HEALTHY_SECONDS.seconds

/** Each consecutive failure doubles the wait. */
private const val BACKOFF = 2

/** The supervisor's answer to one worker exit. */
public sealed interface Decision {
    /** Reopen the session with `resume` after [delay]. */
    public data class Restart(
        public val delay: Duration,
    ) : Decision

    /** Too many consecutive failures: list the session as failed. */
    public data object GiveUp : Decision

    /** A clean exit: leave the worker stopped. */
    public data object Done : Decision
}

/** Restart state for one worker: its run of consecutive failures. */
public class Policy {
    /** Consecutive failures counted so far. */
    public var failures: Int = 0
        private set

    /** What to do after a worker that ran for [uptime] exited; [clean] is status 0 (after `end` or a shutdown). */
    public fun onExit(
        uptime: Duration,
        clean: Boolean,
    ): Decision {
        if (clean) {
            failures = 0
            return Decision.Done
        }
        if (uptime >= HEALTHY_UPTIME) failures = 0
        if (failures < Int.MAX_VALUE) failures++
        return if (failures >= MAX_FAILURES) Decision.GiveUp else Decision.Restart(restartDelay(failures))
    }
}

/** The wait before the retry that follows the [failures]-th consecutive failure: 250 ms, doubling, capped at 30 s. */
public fun restartDelay(failures: Int): Duration {
    var delay = BASE_DELAY
    repeat((failures - 1).coerceAtLeast(0)) {
        if (delay >= MAX_DELAY) return MAX_DELAY
        delay *= BACKOFF
    }
    return minOf(delay, MAX_DELAY)
}
