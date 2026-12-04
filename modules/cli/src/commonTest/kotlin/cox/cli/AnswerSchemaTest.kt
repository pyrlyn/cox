package cox.cli

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

private const val SCHEMA = """{"type":"object","required":["ok"],"properties":{"ok":{"type":"boolean"}}}"""

class AnswerSchemaTest {
    private val schema = AnswerSchema.parse("schema.json", SCHEMA)

    @Test
    fun aMatchingAnswerHasNoErrors() {
        assertEquals(emptyList(), schema.errors("""{"ok":true}"""))
    }

    @Test
    fun anAnswerThatIsNoJsonSaysSo() {
        assertEquals(listOf(AnswerSchema.NOT_JSON), schema.errors("here you go: {\"ok\":true}"))
    }

    @Test
    fun eachMismatchIsALineWithItsPath() {
        val errors = schema.errors("""{"ok":"yes"}""")
        assertEquals(1, errors.size, "$errors")
        assertTrue(errors.single().startsWith("/ok: "), errors.single())
    }

    @Test
    fun theRetryTurnNamesTheFileAndTheErrors() {
        val retry = schema.retry(listOf("/ok: wrong"))
        assertTrue(
            retry.startsWith("Your answer does not match the JSON schema in schema.json:\n- /ok: wrong\n"),
            retry,
        )
    }

    @Test
    fun aSchemaThatIsNoJsonIsRefused() {
        assertFailsWith<RunRefused> { AnswerSchema.parse("bad.json", "{ not json") }
    }
}
