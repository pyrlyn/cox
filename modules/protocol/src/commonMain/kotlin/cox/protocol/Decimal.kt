package cox.protocol

import kotlin.math.absoluteValue
import kotlin.math.roundToLong

private const val BASE = 10L

/**
 * [value] with exactly [digits] decimals, rounded half away from zero: `formatDecimal(0.5, 4)` is `0.5000`. Common
 * Kotlin has no number formatting, so it is built from the scaled integer. A value too large to scale, or not
 * finite, is returned as Kotlin prints it.
 */
public fun formatDecimal(
    value: Double,
    digits: Int,
): String {
    require(digits >= 0) { "digits must not be negative" }
    var scale = 1L
    repeat(digits) { scale *= BASE }
    val scaled = value * scale
    if (!scaled.isFinite() || scaled.absoluteValue >= Long.MAX_VALUE.toDouble()) return value.toString()
    // Rounded on the magnitude: roundToLong sends a tie toward positive infinity, which is toward zero below it.
    val magnitude = scaled.absoluteValue.roundToLong()
    val sign = if (scaled < 0 && magnitude != 0L) "-" else ""
    val fraction = if (digits == 0) "" else "." + (magnitude % scale).toString().padStart(digits, '0')
    return "$sign${magnitude / scale}$fraction"
}
