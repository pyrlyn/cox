package cox.protocol

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlin.test.Test
import kotlin.test.assertEquals

class JsonNumberTest {
    /** What `serde_json::to_string` printed for each value. */
    @Test
    fun numbersAreWrittenAsSerdeJsonWroteThem() {
        val cases =
            mapOf(
                0.0001 to "0.0001",
                0.00001 to "0.00001",
                0.000001 to "1e-6",
                1.234e-7 to "1.234e-7",
                0.031 to "0.031",
                5.0 to "5.0",
                123456.789 to "123456.789",
                1e15 to "1000000000000000.0",
                1e16 to "1e16",
                1.5e300 to "1.5e300",
                -0.5 to "-0.5",
                -0.0 to "-0.0",
                0.0 to "0.0",
            )
        for ((value, text) in cases) assertEquals(text, jsonNumber(value).toString(), "$value")
    }

    @Test
    fun aNumberThatIsNotFiniteIsNull() {
        assertEquals(JsonNull, jsonNumber(Double.NaN))
        assertEquals(JsonNull, jsonNumber(Double.NEGATIVE_INFINITY))
    }

    @Serializable
    private data class Cost(
        @Serializable(with = SerdeDouble::class) val cost: Double,
    )

    @Test
    fun aFieldRoundTripsThroughTheSerdeText() {
        val text = Json.encodeToString(Cost.serializer(), Cost(SMALL))
        assertEquals("""{"cost":0.0001}""", text)
        assertEquals(Cost(SMALL), Json.decodeFromString(Cost.serializer(), text))
    }

    private companion object {
        const val SMALL = 0.0001
    }
}
