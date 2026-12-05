package cox.ext

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class FrontMatterTest {
    private fun header(json: String) = Header(JsonHeaders.read(json))

    @Test
    fun splitsTheHeaderFromTheBody() {
        assertEquals("name: x\n" to "body\n", FrontMatter.split("---\nname: x\n---\nbody\n"))
        assertEquals("name: x\r\n" to "body", FrontMatter.split("---\r\nname: x\r\n---\r\nbody"))
        assertFailsWith<NoFrontMatter> { FrontMatter.split("no header") }
        val open = assertFailsWith<ExtException> { FrontMatter.split("---\nname: x\n") }
        assertEquals("unterminated frontmatter (no closing `---`)", open.message)
    }

    @Test
    fun namesAcceptListAndStringForms() {
        assertEquals(listOf("read", "grep"), FrontMatter.names(Json.parseToJsonElement("""["read", "grep"]""")))
        assertEquals(listOf("Read", "Bash", "grep"), FrontMatter.names(JsonPrimitive("Read, Bash grep")))
        assertTrue(FrontMatter.names(null).isEmpty())
    }

    @Test
    fun namesIgnoreNonStringShapes() {
        assertEquals(listOf("read", "x"), header("""{"tools": ["read", 5, " x ", ""]}""").names("tools"))
        for (json in listOf("""{"tools": 5}""", """{"tools": null}""", """{"tools": {"1": "b"}}""")) {
            assertTrue(header(json).names("tools").isEmpty(), json)
        }
    }

    @Test
    fun aBooleanIsTrueOrFalseAndAQuotedTrueCounts() {
        assertEquals(true, header("""{"disabled": true}""").bool("disabled"))
        assertEquals(true, header("""{"disabled": "true"}""").bool("disabled"))
        assertEquals(null, header("{}").bool("disabled"))
        val yes = assertFailsWith<ExtException> { header("""{"disabled": "yes"}""").bool("disabled") }
        assertEquals("frontmatter: `disabled` must be true or false, not `yes`", yes.message)
        assertTrue('\n' !in yes.message.orEmpty())
    }

    @Test
    fun textRendersNonStringsAsYaml() {
        val metadata = """{"metadata": {"v": 1.0, "beta": "yes", "list": ["a", "b"], "map": {"z": 1, "a": 2}}}"""
        assertEquals(
            mapOf("beta" to "yes", "list" to "- a\n- b", "map" to "z: 1\na: 2", "v" to "1.0"),
            header(metadata).texts("metadata"),
        )
        assertEquals(listOf("beta", "list", "map", "v"), header(metadata).texts("metadata")?.keys?.toList())
        assertEquals("a:\n  - \"1\"\n  - true", FrontMatter.text(Json.parseToJsonElement("""{"a": ["1", true]}""")))
    }

    @Test
    fun aFieldOfTheWrongShapeNamesItself() {
        val list = assertFailsWith<ExtException> { header("""{"name": ["a"]}""").string("name") }
        assertEquals("frontmatter: `name` must be text", list.message)
        assertEquals("5", header("""{"name": 5}""").string("name"))
        assertFailsWith<ExtException> { header("""{"metadata": "x"}""").texts("metadata") }
    }
}
