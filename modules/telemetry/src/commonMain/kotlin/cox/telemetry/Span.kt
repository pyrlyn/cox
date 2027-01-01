package cox.telemetry

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.random.Random

/** What a span stands for on the wire; the numbers are OTLP's. */
internal enum class SpanKind(
    val code: Int,
) {
    INTERNAL(1),
    CLIENT(3),
}

/** One finished span, ready to send. */
internal data class Span(
    val trace: String,
    val id: String,
    val parent: String?,
    val name: String,
    val kind: SpanKind,
    val startNanos: Long,
    val endNanos: Long,
    /** Values already in OTLP's `AnyValue` shape, by [SpanValue]. */
    val attributes: Map<String, JsonObject>,
    val failed: Boolean,
)

/** The `AnyValue` shapes a span uses. OTLP's JSON writes a 64-bit integer as a string. */
internal object SpanValue {
    /** No attribute is longer than this: a name that is not a name must not become a way to carry text. */
    const val MAX_CHARS = 200

    fun text(value: String): JsonObject = JsonObject(mapOf("stringValue" to JsonPrimitive(value.take(MAX_CHARS))))

    fun count(value: Long): JsonObject = JsonObject(mapOf("intValue" to JsonPrimitive(value.toString())))

    fun flag(value: Boolean): JsonObject = JsonObject(mapOf("boolValue" to JsonPrimitive(value)))

    /** JSON has no NaN or infinity, so a cost that is neither is sent as 0. */
    fun amount(value: Double): JsonObject =
        JsonObject(mapOf("doubleValue" to JsonPrimitive(if (value.isFinite()) value else 0.0)))
}

/** Trace and span ids: random bytes in lower-case hex, as OTLP's JSON wants them. */
internal object SpanIds {
    private const val TRACE_BYTES = 16
    private const val SPAN_BYTES = 8

    fun trace(): String = hex(TRACE_BYTES)

    fun span(): String = hex(SPAN_BYTES)

    @OptIn(ExperimentalStdlibApi::class)
    private fun hex(size: Int): String {
        // An id of zeros is invalid in OTLP; one bit in the last byte rules it out.
        val bytes = Random.nextBytes(size)
        if (bytes.all { it.toInt() == 0 }) bytes[size - 1] = 1
        return bytes.toHexString()
    }
}
