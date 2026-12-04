package cox.provider

import cox.protocol.ProviderError
import cox.protocol.ProviderEvent
import cox.protocol.ProviderException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** When a failed call is tried again, and how long to wait first. */
public data class RetryPolicy(
    /** Attempts after the first; 0 switches retries off. */
    public val maxRetries: Int = DEFAULT_MAX_RETRIES,
    /** The first wait; it doubles with every attempt. */
    public val base: Duration = 1.seconds,
) {
    /**
     * The wait before retry number [attempt], from 0: `base * 2^attempt`, moved by up to a quarter either way so
     * sessions that failed together do not come back together. The server's `retry-after` wins when it sent
     * one, capped so a misconfigured proxy cannot park a session. [noise] is a number in `[0, 1)`.
     */
    public fun delay(
        attempt: Int,
        retryAfterS: Long?,
        noise: Double,
    ): Duration {
        if (retryAfterS != null) return minOf(retryAfterS, MAX_RETRY_AFTER_S).seconds
        val jitter = noise * JITTER_SPAN - MAX_JITTER
        return base * (1 shl minOf(attempt, MAX_DOUBLINGS)) * (1.0 + jitter)
    }

    public companion object {
        public const val DEFAULT_MAX_RETRIES: Int = 4
        private const val MAX_RETRY_AFTER_S = 60L
        private const val MAX_JITTER = 0.25
        private const val JITTER_SPAN = 0.5
        private const val MAX_DOUBLINGS = 16

        /** Which failures are worth another attempt. */
        public fun retryable(error: ProviderError): Boolean =
            error is ProviderError.RateLimited ||
                error == ProviderError.Overloaded ||
                error == ProviderError.Network ||
                error == ProviderError.Timeout
    }
}

/**
 * Runs [attempt] until it completes, fails for good, or fails after it has already sent an event. What was sent
 * cannot be taken back (the caller holds half a message), so a retry happens only before the first event. Each
 * wait is announced with a [ProviderEvent.Retrying]; cancelling the collector during a wait ends the call.
 */
public fun retrying(
    policy: RetryPolicy,
    noise: () -> Double = Random::nextDouble,
    attempt: () -> Flow<ProviderEvent>,
): Flow<ProviderEvent> =
    flow {
        var failures = 0
        while (true) {
            var delivered = false
            try {
                attempt().collect {
                    delivered = true
                    emit(it)
                }
                break
            } catch (failure: ProviderException) {
                val again = !delivered && failures < policy.maxRetries && RetryPolicy.retryable(failure.error)
                if (!again) throw failure
                val retryAfter = (failure.error as? ProviderError.RateLimited)?.retryAfter
                val wait = policy.delay(failures, retryAfter, noise())
                failures += 1
                emit(ProviderEvent.Retrying(attempt = failures, afterMs = wait.inWholeMilliseconds))
                delay(wait)
            }
        }
    }
