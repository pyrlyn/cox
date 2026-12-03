package cox.provider

import cox.protocol.ProviderError
import cox.protocol.ProviderEvent
import cox.protocol.ProviderException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class RetryTest {
    private val fast = RetryPolicy(maxRetries = 4, base = 1.milliseconds)

    // The middle of the jitter range: the wait is exactly the nominal one.
    private val level = { 0.5 }

    // An attempt that fails [failures] times with [error] before it answers, and counts how often it was made.
    private class Flaky(
        private val failures: Int,
        private val error: ProviderError,
    ) {
        var calls = 0

        fun attempt(): Flow<ProviderEvent> =
            flow {
                calls += 1
                if (calls <= failures) throw ProviderException(error)
                emit(ProviderEvent.ToolUseEnd)
            }
    }

    @Test
    fun theWaitDoublesAndStaysWithinAQuarterOfTheNominalOne() {
        val policy = RetryPolicy()

        for (attempt in 0..5) {
            val nominal = (1 shl attempt).seconds
            assertEquals(nominal, policy.delay(attempt, null, noise = 0.5))
            assertEquals(nominal * 0.75, policy.delay(attempt, null, noise = 0.0))
            assertTrue(policy.delay(attempt, null, noise = 0.999) < nominal * 1.25)
        }
    }

    @Test
    fun theServersRetryAfterWinsUpToAMinute() {
        val policy = RetryPolicy()

        assertEquals(7.seconds, policy.delay(0, 7, noise = 0.0))
        assertEquals(60.seconds, policy.delay(0, 3600, noise = 0.0))
    }

    @Test
    fun onlyTransientFailuresAreWorthAnotherAttempt() {
        val transient =
            listOf(
                ProviderError.RateLimited(null),
                ProviderError.Overloaded,
                ProviderError.Network,
                ProviderError.Timeout,
            )
        val permanent =
            listOf(
                ProviderError.Auth,
                ProviderError.BadRequest("no"),
                ProviderError.ContextTooLong(1, 2),
                ProviderError.Refusal(""),
                ProviderError.Cancelled,
                ProviderError.Parse(1),
                ProviderError.Unsupported("x"),
            )

        transient.forEach { assertTrue(RetryPolicy.retryable(it), "$it") }
        permanent.forEach { assertFalse(RetryPolicy.retryable(it), "$it") }
    }

    @Test
    fun aTransientFailureIsRetriedAndEveryWaitIsAnnounced() =
        runTest {
            val flaky = Flaky(failures = 2, error = ProviderError.Overloaded)

            val events = retrying(fast, level, flaky::attempt).toList()

            assertEquals(3, flaky.calls)
            assertEquals(
                listOf(
                    ProviderEvent.Retrying(1, afterMs = 1),
                    ProviderEvent.Retrying(2, afterMs = 2),
                    ProviderEvent.ToolUseEnd,
                ),
                events,
            )
            assertEquals(3, currentTime)
        }

    @Test
    fun itGivesUpAfterTheLastRetry() =
        runTest {
            val flaky = Flaky(failures = Int.MAX_VALUE, error = ProviderError.Network)

            val failure = assertFailsWith<ProviderException> { retrying(fast, level, flaky::attempt).toList() }

            assertEquals(ProviderError.Network, failure.error)
            assertEquals(5, flaky.calls)
        }

    @Test
    fun aPermanentFailureIsNeverRetried() =
        runTest {
            val flaky = Flaky(failures = Int.MAX_VALUE, error = ProviderError.Auth)

            val failure = assertFailsWith<ProviderException> { retrying(fast, level, flaky::attempt).toList() }

            assertEquals(ProviderError.Auth, failure.error)
            assertEquals(1, flaky.calls)
        }

    @Test
    fun noRetriesMeansOneAttempt() =
        runTest {
            val flaky = Flaky(failures = 1, error = ProviderError.Overloaded)

            assertFailsWith<ProviderException> { retrying(RetryPolicy(maxRetries = 0), level, flaky::attempt).toList() }

            assertEquals(1, flaky.calls)
        }

    @Test
    fun nothingIsRetriedOnceAnEventWasSent() =
        runTest {
            var calls = 0
            val seen = mutableListOf<ProviderEvent>()
            val attempt = {
                flow {
                    calls += 1
                    emit(ProviderEvent.TextDelta("hi"))
                    throw ProviderException(ProviderError.Network)
                }
            }

            val failure = assertFailsWith<ProviderException> { retrying(fast, level, attempt).collect { seen += it } }

            assertEquals(ProviderError.Network, failure.error)
            assertEquals(1, calls)
            assertEquals(listOf<ProviderEvent>(ProviderEvent.TextDelta("hi")), seen)
        }

    @Test
    fun aRateLimitWaitsAsLongAsTheServerAsked() =
        runTest {
            val flaky = Flaky(failures = 1, error = ProviderError.RateLimited(retryAfter = 7))

            val events = retrying(fast, level, flaky::attempt).toList()

            assertEquals(ProviderEvent.Retrying(1, afterMs = 7_000), events.first())
            assertEquals(7_000, currentTime)
        }

    @Test
    fun cancellingDuringAWaitEndsTheCall() =
        runTest {
            val flaky = Flaky(failures = Int.MAX_VALUE, error = ProviderError.Overloaded)
            val slow = RetryPolicy(maxRetries = 1, base = 30.seconds)
            val seen = mutableListOf<ProviderEvent>()

            val call = launch { retrying(slow, level, flaky::attempt).collect { seen += it } }
            runCurrent()
            advanceTimeBy(1.seconds)
            call.cancel()
            call.join()

            assertEquals(1, flaky.calls)
            assertEquals(listOf<ProviderEvent>(ProviderEvent.Retrying(1, afterMs = 30_000)), seen)
            assertTrue(call.isCancelled)
        }
}
