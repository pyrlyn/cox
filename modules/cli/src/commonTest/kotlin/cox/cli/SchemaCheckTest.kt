package cox.cli

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SchemaCheckTest {
    private fun errors(
        schema: String,
        value: String,
    ): List<String> = SchemaCheck(Json.parseToJsonElement(schema)).errors(Json.parseToJsonElement(value))

    @Test
    fun typesAndAWholeNumberAsAnInteger() {
        assertEquals(emptyList(), errors("""{"type":"integer"}""", "3"))
        assertEquals(emptyList(), errors("""{"type":"integer"}""", "3.0"))
        assertEquals(listOf("/: expected integer, got number"), errors("""{"type":"integer"}""", "3.5"))
        assertEquals(emptyList(), errors("""{"type":["string","null"]}""", "null"))
        assertEquals(
            listOf("/: expected string or null, got boolean"),
            errors("""{"type":["string","null"]}""", "true"),
        )
    }

    @Test
    fun objectsCheckRequiredPropertiesAndWhatElseIsAllowed() {
        val schema =
            """{"type":"object","required":["a"],""" +
                """"properties":{"a":{"type":"string"}},"additionalProperties":false}"""
        assertEquals(emptyList(), errors(schema, """{"a":"x"}"""))
        assertEquals(listOf("/: missing required property `a`"), errors(schema, "{}"))
        assertEquals(listOf("/b: nothing is allowed here"), errors(schema, """{"a":"x","b":1}"""))
        assertEquals(listOf("/a: expected string, got integer"), errors(schema, """{"a":1}"""))
    }

    @Test
    fun arraysCheckEveryItemAndTheirCount() {
        val schema = """{"type":"array","items":{"enum":["x","y"]},"minItems":1,"uniqueItems":true}"""
        assertEquals(emptyList(), errors(schema, """["x","y"]"""))
        assertEquals(listOf("/: has 0 items, fewer than 1"), errors(schema, "[]"))
        assertEquals(listOf("/1: \"z\" is not one of [\"x\",\"y\"]"), errors(schema, """["x","z"]"""))
        assertEquals(listOf("/: items are not unique"), errors(schema, """["x","x"]"""))
    }

    @Test
    fun stringAndNumberBounds() {
        assertEquals(listOf("/: has 1 characters, fewer than 2"), errors("""{"minLength":2}""", "\"a\""))
        assertEquals(listOf("/: does not match the pattern `^a+$`"), errors("""{"pattern":"^a+$"}""", "\"ab\""))
        assertEquals(listOf("/: 0.0 is not above 0.0"), errors("""{"exclusiveMinimum":0}""", "0"))
        assertEquals(emptyList(), errors("""{"maximum":10}""", "10"))
    }

    @Test
    fun combinatorsAndLocalReferences() {
        val schema =
            """{"${'$'}defs":{"n":{"type":"number"}},""" +
                """"anyOf":[{"${'$'}ref":"#/${'$'}defs/n"},{"type":"string"}]}"""
        assertEquals(emptyList(), errors(schema, "1"))
        assertEquals(listOf("/: matches none of the `anyOf` schemas"), errors(schema, "true"))
        assertEquals(listOf("/: matches the `not` schema"), errors("""{"not":{"const":1}}""", "1.0"))
        assertEquals(
            listOf("/: matches 2 of the `oneOf` schemas, not exactly one"),
            errors("""{"oneOf":[true,{}]}""", "1"),
        )
    }

    @Test
    fun aKeywordTheCheckDoesNotReadIsNamed() {
        val schema = Json.parseToJsonElement("""{"title":"t","properties":{"if":{"if":true,"format":"date"}}}""")
        assertEquals(setOf("if"), keywordsIn(schema))
    }

    @Test
    fun aSchemaWithAnUnreadKeywordOrABadPatternIsRefused() {
        val unread = assertFailsWith<RunRefused> { AnswerSchema.parse("s.json", """{"dependentRequired":{}}""") }
        assertEquals("--json-schema s.json: cox does not check `dependentRequired`", unread.message)
        val pattern = assertFailsWith<RunRefused> { AnswerSchema.parse("s.json", """{"pattern":"("}""") }
        assertTrue(pattern.message.orEmpty().endsWith("the pattern `(` does not compile"), pattern.message)
        assertFailsWith<RunRefused> { AnswerSchema.parse("s.json", "\"a string\"") }
    }
}
