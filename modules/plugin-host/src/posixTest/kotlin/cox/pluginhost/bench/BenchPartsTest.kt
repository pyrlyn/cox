package cox.pluginhost.bench

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds

class BenchPartsTest {
    @Test
    fun quantilesTakeTheSampleAtTheRoundedRank() {
        val samples = Samples()
        for (value in 1..20) samples.add(value.milliseconds)

        assertEquals(11.milliseconds, samples.median)
        assertEquals(19.milliseconds, samples.p95)
        assertEquals(1.milliseconds, samples.quantile(0.0))
        assertEquals("11.000 / 19.000", samples.cell())
    }

    @Test
    fun samplesAddRunByRun() {
        val a = Samples().apply { listOf(1, 2).forEach { add(it.milliseconds) } }
        val b = Samples().apply { listOf(10, 20).forEach { add(it.milliseconds) } }

        assertEquals(listOf(11.milliseconds, 22.milliseconds), (a + b).values)
        assertFailsWith<IllegalArgumentException> { a + Samples() }
        assertFailsWith<IllegalArgumentException> { Samples().median }
    }

    @Test
    fun millisecondsKeepMicroseconds() {
        assertEquals("0.042", 42.microseconds.ms())
        assertEquals("12.005", 12_005.microseconds.ms())
    }

    @Test
    fun theHostCallModuleCallsTheHostOncePerRound() {
        val module = HostCallModule()

        assertEquals(1000, module.calls(1000))
        assertEquals(1000, module.loop(1000))
    }
}
