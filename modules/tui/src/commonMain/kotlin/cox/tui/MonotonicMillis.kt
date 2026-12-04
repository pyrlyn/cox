package cox.tui

import kotlin.time.TimeSource

/** Milliseconds since the call on a monotonic clock: the default clock of the text area and the loop. */
internal fun monotonicMillis(): () -> Long {
    val start = TimeSource.Monotonic.markNow()
    return { start.elapsedNow().inWholeMilliseconds }
}
