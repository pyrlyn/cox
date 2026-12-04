package cox.protocol

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonUnquotedLiteral

// ryu writes digits in place while the decimal point falls within 16 of them, and leading zeros down to `0.0000x`.
private const val MAX_PLAIN_POINT = 16
private const val MIN_PLAIN_POINT = -4

/**
 * [value] as a JSON number in the text serde_json wrote, which scripts that read the archive's output compare:
 * `0.0001` and `5.0`, where Kotlin writes `1.0E-4`. Not a finite number is `null`, as in serde_json.
 */
@OptIn(ExperimentalSerializationApi::class)
public fun jsonNumber(value: Double): JsonPrimitive =
    if (value.isFinite()) JsonUnquotedLiteral(serdeText(value)) else JsonNull

/** A [Double] field written by [jsonNumber] in JSON, and as a plain double in any other format. */
public object SerdeDouble : KSerializer<Double> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("cox.protocol.SerdeDouble", PrimitiveKind.DOUBLE)

    override fun serialize(
        encoder: Encoder,
        value: Double,
    ) {
        if (encoder is JsonEncoder) encoder.encodeJsonElement(jsonNumber(value)) else encoder.encodeDouble(value)
    }

    override fun deserialize(decoder: Decoder): Double = decoder.decodeDouble()
}

/** ryu's text for a finite [value]: the shortest digits that read back, laid out as ryu lays them out. */
internal fun serdeText(value: Double): String {
    if (value == 0.0) return if (1.0 / value < 0) "-0.0" else "0.0"
    val text = value.toString()
    // Kotlin's text has the shortest digits already; only their layout differs from ryu's.
    val (digits, point) = significant(text.removePrefix("-"))
    val body =
        when {
            point >= digits.length && point <= MAX_PLAIN_POINT -> digits + "0".repeat(point - digits.length) + ".0"
            point in 1..MAX_PLAIN_POINT -> digits.substring(0, point) + "." + digits.substring(point)
            point in MIN_PLAIN_POINT..0 -> "0." + "0".repeat(-point) + digits
            else -> (if (digits.length == 1) digits else "${digits[0]}.${digits.substring(1)}") + "e${point - 1}"
        }
    return if (text.startsWith('-')) "-$body" else body
}

/** The significant digits of a positive [text] (`1.5E-4`, `0.031`) and where the decimal point falls in them. */
private fun significant(text: String): Pair<String, Int> {
    val e = text.indexOfFirst { it == 'E' || it == 'e' }
    val mantissa = if (e < 0) text else text.substring(0, e)
    val exponent = if (e < 0) 0 else text.substring(e + 1).toInt()
    val all = mantissa.replace(".", "")
    val lead = all.indexOfFirst { it != '0' }
    return all.substring(lead).trimEnd('0') to mantissa.substringBefore('.').length + exponent - lead
}
