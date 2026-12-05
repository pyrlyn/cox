package cox.ext

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class KitHeadersTest {
    private fun header(yaml: String) = FrontMatter.parse("---\n$yaml---\n", KitHeaders).first

    @Test
    fun yaml12BooleansStayText() {
        assertEquals(listOf("yes"), header("tools: yes\n").names("tools"))
        assertFailsWith<ExtException> { header("disabled: yes\n").bool("disabled") }
        assertFailsWith<ExtException> { header("disabled: off\n").bool("disabled") }
        assertEquals(true, header("disabled: True\n").bool("disabled"))
    }

    // The one reading that changed in the archive when it moved to serde-saphyr: a quoted `'true'` is a boolean.
    @Test
    fun aQuotedTrueIsABoolean() {
        assertEquals(true, header("disabled: 'true'\n").bool("disabled"))
    }

    @Test
    fun namesIgnoreNonStringShapes() {
        assertEquals(listOf("read", "x"), header("tools: [read, 5, ' x ', '']\n").names("tools"))
        for (yaml in listOf("tools: 5\n", "tools: ~\n", "tools: {1: b}\n")) {
            assertTrue(header(yaml).names("tools").isEmpty(), yaml)
        }
    }

    @Test
    fun textRendersNonStringsAsYaml() {
        val yaml = "metadata:\n  v: 1.0\n  beta: yes\n  inf: .inf\n  list: [a, b]\n  map: {z: 1, a: 2}\n"
        assertEquals(
            mapOf("beta" to "yes", "inf" to ".inf", "list" to "- a\n- b", "map" to "z: 1\na: 2", "v" to "1.0"),
            header(yaml).texts("metadata"),
        )
    }

    @Test
    fun aBrokenHeaderIsOneLine() {
        val error = assertFailsWith<ExtException> { header("name: [unclosed\n") }
        assertTrue(error.message.orEmpty().startsWith("frontmatter: "), error.message)
        assertTrue('\n' !in error.message.orEmpty(), error.message)
        assertFailsWith<ExtException> { header("- a\n- b\n") }
        assertEquals(emptyMap(), header("").fields)
    }
}
