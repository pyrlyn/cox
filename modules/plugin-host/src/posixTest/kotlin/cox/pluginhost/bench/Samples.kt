package cox.pluginhost.bench

import kotlin.math.roundToInt
import kotlin.time.Duration

/** Timings of one measure, read as the archive's benchmark read them: a quantile is the sample at its rounded rank. */
internal class Samples {
    private val recorded = ArrayList<Duration>()

    val values: List<Duration> get() = recorded

    fun add(duration: Duration) {
        recorded += duration
    }

    fun quantile(q: Double): Duration {
        require(recorded.isNotEmpty()) { "no samples" }
        require(q in 0.0..1.0) { "quantile $q is outside 0..1" }
        val sorted = recorded.sorted()
        return sorted[((sorted.size - 1) * q).roundToInt()]
    }

    val median: Duration get() = quantile(MEDIAN)

    val p95: Duration get() = quantile(P95)

    /** `median / p95` in milliseconds, the form the report's cells take. */
    fun cell(): String = "${median.ms()} / ${p95.ms()}"

    /** Sample by sample: a warm start is an instantiate and a `cox_init` of the same run. */
    operator fun plus(other: Samples): Samples {
        require(recorded.size == other.recorded.size) { "${recorded.size} and ${other.recorded.size} samples" }
        val sum = Samples()
        for (index in recorded.indices) sum.add(recorded[index] + other.recorded[index])
        return sum
    }

    companion object {
        const val MEDIAN = 0.5
        const val P95 = 0.95
    }
}

/** Milliseconds with three decimals: microsecond resolution, which is what the budgets need. */
internal fun Duration.ms(): String {
    val micros = inWholeMicroseconds
    return "${micros / MICROS_PER_MS}.${(micros % MICROS_PER_MS).toString().padStart(MS_DECIMALS, '0')}"
}

private const val MICROS_PER_MS = 1000
private const val MS_DECIMALS = 3
