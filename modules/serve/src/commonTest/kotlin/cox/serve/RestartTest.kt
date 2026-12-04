package cox.serve

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** The restart policy's tests in the archive's `restart.rs`. */
class RestartTest {
    private val short = 1.seconds

    @Test
    fun delaysDoubleFrom250msToA30sCap() {
        assertEquals(listOf(250, 500, 1000, 2000).map { it.milliseconds }, (1..4).map(::restartDelay))
        assertEquals(4.seconds, restartDelay(5))
        assertEquals(30.seconds, restartDelay(8))
        assertEquals(30.seconds, restartDelay(Int.MAX_VALUE))

        val policy = Policy()
        assertEquals(Decision.Restart(250.milliseconds), policy.onExit(short, false))
        assertEquals(Decision.Restart(500.milliseconds), policy.onExit(short, false))
    }

    @Test
    fun givesUpAfterFiveConsecutiveFailures() {
        val policy = Policy()
        repeat(4) { assertIs<Decision.Restart>(policy.onExit(short, false)) }
        assertEquals(Decision.GiveUp, policy.onExit(short, false))
        assertEquals(5, policy.failures)
    }

    @Test
    fun thirtySecondsOfLifeResetTheCount() {
        val policy = Policy()
        repeat(4) { policy.onExit(short, false) }
        assertEquals(Decision.Restart(250.milliseconds), policy.onExit(30.seconds, false))
        assertEquals(1, policy.failures)
        // One second short of healthy does not reset.
        assertEquals(Decision.Restart(500.milliseconds), policy.onExit(29.seconds, false))
    }

    @Test
    fun aCleanExitIsNeverRestarted() {
        val policy = Policy()
        policy.onExit(short, false)
        assertEquals(Decision.Done, policy.onExit(short, true))
        assertEquals(Decision.Done, policy.onExit(1.hours, true))
        assertEquals(0, policy.failures)
    }
}
