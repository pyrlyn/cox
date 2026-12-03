package cox.tokens

import cox.protocol.Content
import cox.protocol.CoxJson
import cox.protocol.Message
import cox.protocol.Request
import cox.protocol.Role
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EstimateTest {
    private class Counted(
        val name: String,
        val request: Request,
        val tokens: Int,
    )

    private fun fixtures(): List<Counted> =
        CountTokensFixtures.files.map { (name, text) ->
            val fixture = CoxJson.parseToJsonElement(text).jsonObject
            Counted(
                name = name,
                request = CoxJson.decodeFromJsonElement(Request.serializer(), fixture.getValue("request")),
                tokens = fixture.getValue("input_tokens").jsonPrimitive.int,
            )
        }

    @Test
    fun estimateIsWithin15PercentOfEveryFixture() {
        val cases = fixtures()
        assertTrue(cases.size >= 5, "expected at least 5 fixtures")
        for (case in cases) {
            val got = estimate(case.request).tokens
            val low = floor(case.tokens * 0.85).toInt()
            val high = ceil(case.tokens * 1.15).toInt()
            assertTrue(got in low..high, "${case.name}: estimate $got is outside $low..$high (${case.tokens})")
        }
    }

    @Test
    fun estimateIsAlwaysFlaggedEstimated() {
        assertTrue(estimate(fixtures().first().request).estimated)
    }

    @Test
    fun everyImageCostsTheSameWhateverItsSize() {
        val request = fixtures().first().request
        val before = estimate(request).tokens
        val images =
            Message(
                role = Role.USER,
                content =
                    listOf(
                        Content.Image(mediaType = "image/png", dataB64 = "iVBORw=="),
                        Content.Image(mediaType = "image/png", dataB64 = "A".repeat(4000)),
                    ),
            )

        val after = estimate(request.copy(messages = request.messages + images)).tokens

        assertEquals(before + 1 + 2 * IMAGE_TOKEN_ESTIMATE.toInt(), after)
    }

    @Test
    fun schemaKeysAreCountedAtEveryDepth() {
        val schema =
            CoxJson.parseToJsonElement(
                """
                {
                  "type": "object",
                  "properties": {
                    "path": {"type": "string"},
                    "opts": {"type": "object", "properties": {"limit": {"type": "integer"}}}
                  }
                }
                """.trimIndent(),
            )

        // type, properties; path, opts; path.type; opts.type, opts.properties; limit; limit.type.
        assertEquals(9, countJsonKeys(schema))
    }

    @Test
    fun keysInsideArraysCountAndTheArrayDoesNot() {
        assertEquals(2, countJsonKeys(CoxJson.parseToJsonElement("""[{"a": 1}, {"b": [2, 3]}]""")))
    }
}
