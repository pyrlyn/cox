package cox.syntax

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A hand-built node: what the outline reads from a tree, without a parser. */
private class FakeNode(
    override val kind: String,
    override val text: String = "",
    private val rows: IntRange = 0..0,
    override val startByte: Int = 0,
    override val children: List<SyntaxNode> = emptyList(),
    private val fields: Map<String, SyntaxNode> = emptyMap(),
) : SyntaxNode {
    override val isNamed: Boolean = true
    override val startRow: Int get() = rows.first
    override val endRow: Int get() = rows.last
    override val hasError: Boolean = false
    override val endByte: Int get() = startByte + text.encodeToByteArray().size

    override fun child(name: String): SyntaxNode? = fields[name]
}

class OutlineTest {
    private val none = Outlines(parser = null)

    @Test
    fun outlineFallsBackToMarkdownHeadings() {
        assertEquals("1-1: # Title\n5-5: ## Section", none.outline("x.md", "# Title\n\ntext\n\n## Section\n"))
    }

    @Test
    fun outlineFallsBackToKeywordLinesForAnUnknownExtension() {
        // No grammar for lua and no keyword line in this text, so an empty outline is the honest answer.
        assertEquals("(no outline entries found)", none.outline("x.lua", "local x = 1\nfunction foo()\nend\n"))
    }

    @Test
    fun withoutAParserAKnownExtensionUsesTheKeywordLines() {
        assertEquals("1-1: pub fn a() {}\n3-3: fn b() {}", none.outline("dir.d/x.rs", "pub fn a() {}\n\n  fn b() {}\n"))
        assertNull(none.definitions("x.rs", "fn a() {}"))
    }

    @Test
    fun aDefinitionIsNamedSpannedAndCutAtItsBody() {
        val body = FakeNode("block", "{\n    1\n}", startByte = 23)
        val name = FakeNode("identifier", "bar")
        val function =
            FakeNode(
                "function_item",
                "fn bar(&self)\n  -> u32 {\n    1\n}",
                rows = 3..6,
                children = listOf(name, body),
                fields = mapOf("name" to name),
            )
        val outlines = Outlines { _, _ -> FakeNode("source_file", children = listOf(function)) }
        assertEquals(listOf(Def("bar", 4, 7, "fn bar(&self) -> u32")), outlines.definitions("x.rs", "ignored"))
        assertEquals("4-7: fn bar(&self) -> u32", outlines.outline("x.rs", "ignored"))
    }

    @Test
    fun aParseThatFindsNoDefinitionFallsBackToTheKeywordLines() {
        val outlines = Outlines { _, _ -> FakeNode("source_file") }
        assertEquals("1-1: pub mod a;", outlines.outline("x.rs", "pub mod a;\n"))
    }

    @Test
    fun aDefinitionMatchesItsFullNameOrATrailingPart() {
        val method = Def("Foo::bar", 1, 2, "fn bar()")
        assertTrue(method.matches("bar"))
        assertTrue(method.matches(" Foo.bar "))
        assertFalse(method.matches("ar"))
        assertFalse(Def("", 1, 1, "impl").matches(""))
    }
}
