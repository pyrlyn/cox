package cox.pluginhost

import cox.pluginapi.Limits
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

class CallBudgetTest {
    @Test
    fun limitsDefaultAndClampAsTheArchiveDid() {
        val defaults = PluginLimits.of(Limits())
        val asked = PluginLimits.of(Limits(memoryMib = 2u, callMs = 30_000u))
        val tooMuch = PluginLimits.of(Limits(memoryMib = 1024u))

        assertEquals(16L * 1024 * 1024, defaults.memoryBytes)
        assertEquals(200.milliseconds, defaults.callCap)
        assertEquals(2L * 1024 * 1024, asked.memoryBytes)
        assertEquals(30_000.milliseconds, asked.callCap)
        assertEquals(64L * 1024 * 1024, tooMuch.memoryBytes)
    }

    @Test
    fun aDeadlineBuysTwoMillionInstructionsPerMillisecond() {
        assertEquals(40_000_000, CallBudget.gas(Deadlines.RENDER))
        assertEquals(100_000_000, CallBudget.gas(Deadlines.EVENTS))
        assertEquals(1_000_000_000, CallBudget.gas(Deadlines.SELECT))
        assertEquals(4_000_000_000, CallBudget.gas(Deadlines.CANVAS))
        assertEquals(10_000_000_000, CallBudget.gas(Deadlines.COMMAND))
        assertEquals(400_000_000, CallBudget.gas(PluginLimits.of(Limits()).callCap))
    }

    @Test
    fun theGasOfAnyDeadlineIsPositiveAndNeverOverflows() {
        assertEquals(CallBudget.GAS_PER_MILLISECOND, CallBudget.gas(Duration.ZERO))
        assertEquals(Long.MAX_VALUE, CallBudget.gas(Duration.INFINITE))
    }
}
