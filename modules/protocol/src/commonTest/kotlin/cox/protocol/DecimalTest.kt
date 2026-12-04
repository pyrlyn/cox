package cox.protocol

import kotlin.test.Test
import kotlin.test.assertEquals

class DecimalTest {
    @Test
    fun valuesGetExactlyTheDigitsAsked() {
        assertEquals("0.5000", formatDecimal(0.5, 4))
        assertEquals("1.2346", formatDecimal(1.23456, 4))
        assertEquals("0.0100", formatDecimal(0.01, 4))
        assertEquals("12.3", formatDecimal(12.25, 1))
        assertEquals("3", formatDecimal(2.5, 0))
        assertEquals("0.00", formatDecimal(0.0, 2))
    }

    @Test
    fun negativesKeepTheirSignAndRoundAwayFromZero() {
        assertEquals("-0.13", formatDecimal(-0.125, 2))
        assertEquals("-1.00", formatDecimal(-1.0, 2))
    }

    @Test
    fun valuesThatCannotBeScaledPrintAsKotlinDoes() {
        assertEquals(Double.NaN.toString(), formatDecimal(Double.NaN, 2))
        assertEquals(Double.POSITIVE_INFINITY.toString(), formatDecimal(Double.POSITIVE_INFINITY, 2))
        assertEquals(1e300.toString(), formatDecimal(1e300, 4))
    }

    @Test
    fun theCacheRatioIsReadOverEverythingSeen() {
        assertEquals(0.0, Usage(0, 10, 0, 0, estimated = false, costUsd = 0.0, latencyMs = 0).cacheRatio())
        assertEquals(0.75, Usage(20, 0, 75, 5, estimated = false, costUsd = 0.0, latencyMs = 0).cacheRatio())
    }
}
