package cox.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select

/**
 * Runs [work] until it returns or [signal] completes, whichever is first. On the signal the work is cancelled
 * and waited for, so whatever it had started is over when this returns `null`.
 *
 * An interrupt is a coroutine cancellation of the one thing the turn is waiting on, never of the turn itself:
 * the turn still has events to record.
 */
internal suspend fun <T : Any> interruptible(
    signal: Deferred<Unit>,
    work: suspend CoroutineScope.() -> T,
): T? =
    coroutineScope {
        val running = async(block = work)
        select<T?> {
            // First, so a signal that is already there wins over work that is already done.
            signal.onAwait {
                running.cancelAndJoin()
                null
            }
            running.onAwait { it }
        }
    }
