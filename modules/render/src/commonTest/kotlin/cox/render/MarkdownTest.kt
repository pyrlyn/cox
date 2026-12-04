package cox.render

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MarkdownTest {
    @Test
    fun headingsListsAndInlineCodeKeepTheirMarkers() {
        val lines = renderMarkdown("# Title\n\nSome `code` here\n\n- one\n- two\n  - nested\n\n1. a\n2. b", look())
        assertEquals(
            listOf("# Title", "", "Some code here", "", "• one", "• two", "  • nested", "", "1. a", "2. b"),
            lines.texts(),
        )
        assertTrue(Modifier.BOLD in lines[0].spans[0].style.modifiers)
        assertEquals(AnsiColor.CYAN, lines[2].spans[1].style.fg)
    }

    @Test
    fun fencedCodeIsHighlightedPerLine() {
        val lines = renderMarkdown("```rust\nfn main() {}\nlet x = 1;\n```", look())
        assertEquals(listOf("fn main() {}", "let x = 1;"), lines.texts())
        assertTrue(lines[0].spans.size > 1)
        assertEquals(SyntaxTheme.DARK.color("keyword"), lines[0].spans[0].style.fg)
    }

    @Test
    fun tablesAlignColumnsUnderABoldHeader() {
        val lines = renderMarkdown("| a | bb |\n|---|---|\n| ccc | d |", look())
        assertEquals(listOf("a    bb", "───  ──", "ccc  d"), lines.texts())
        assertTrue(Modifier.BOLD in lines[0].style.modifiers)
    }

    @Test
    fun aTableWiderThanTheViewBecomesRecords() {
        val lines = renderMarkdown("| name | value |\n|---|---|\n| a | 1 |\n| b | 2 |", look(width = 8))
        assertEquals(listOf("name: a", "value: 1", "", "name: b", "value: 2"), lines.texts())
    }

    @Test
    fun theAsciiSetReplacesEveryMarkdownGlyph() {
        val rendered =
            renderMarkdown("- one\n\n---\n\n> quoted\n\n| a | bb |\n|---|---|\n| ccc | d |", look(Glyphs.ASCII))
                .texts()
                .joinToString("\n")
        assertTrue(rendered.all { it.code < 128 }, rendered)
        assertTrue("- one" in rendered, rendered)
        assertTrue("| quoted" in rendered, rendered)
        assertTrue("---  --" in rendered, rendered)
    }

    @Test
    fun anOpenFenceWhileStreamingStillRendersAsCode() {
        assertEquals(listOf("text", "", "echo hi"), renderMarkdown("text\n\n```sh\necho hi", look()).texts())
    }

    @Test
    fun aFileExtensionHighlightsLikeALanguageToken() {
        val byExt = highlightLines("rs", listOf("fn main() {}"), look())
        val byLang = highlightLines("rust", listOf("fn main() {}"), look())
        assertTrue(byExt[0].spans.size > 1)
        assertEquals(byLang, byExt)
    }

    @Test
    fun anUnknownLanguageRendersPlain() {
        val lines = highlightLines("cobol", listOf("fn main() {}"), look())
        assertEquals(listOf("fn main() {}"), lines.texts())
        assertEquals(1, lines[0].spans.size)
    }

    @Test
    fun aShownUrlIsMarkedAsALink() {
        val spans = renderMarkdown("see <https://x.dev/b>", look()).single().spans
        assertEquals(listOf(null, Link.Shown), spans.map { it.link })
    }

    @Test
    fun theBlankLineAfterTheLastBlockIsDropped() {
        assertEquals(listOf("a", "", "b"), renderMarkdown("a\n\nb\n\n", look()).texts())
        assertEquals(emptyList(), renderMarkdown("", look()))
    }
}
