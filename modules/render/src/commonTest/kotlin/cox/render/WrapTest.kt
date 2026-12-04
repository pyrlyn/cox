package cox.render

import kotlin.test.Test
import kotlin.test.assertEquals

class WrapTest {
    @Test
    fun aWordBreakKeepsTheIndent() {
        val lines = wrap(listOf(Line.raw("  • one two three four")), 12, COLUMNS)
        assertEquals(listOf("  • one two ", "  three four"), lines.texts())
    }

    @Test
    fun aWideWordSplitsByDisplayWidth() {
        val lines = wrap(listOf(Line.raw("ééééééé 漢字漢字")), 4, COLUMNS)
        assertEquals(listOf("éééé", "ééé ", "漢字", "漢字"), lines.texts())
    }

    @Test
    fun theLineStyleIsKeptOnEverySpan() {
        val lines = wrap(listOf(Line(listOf(Span("aaa bbb")), Style.BOLD)), 4, COLUMNS)
        assertEquals(listOf("aaa ", "bbb"), lines.texts())
        for (line in lines) for (span in line.spans) assertEquals(Style.BOLD, span.style)
    }

    @Test
    fun spanStylesSurviveABreak() {
        val red = Style(fg = AnsiColor.RED)
        val lines = wrap(listOf(Line(listOf(Span("aa "), Span("bbb ccc", red)))), 7, COLUMNS)
        assertEquals(listOf("aa bbb ", "ccc"), lines.texts())
        assertEquals(listOf(Style.PLAIN, red), lines[0].spans.map { it.style })
        assertEquals(listOf(red), lines[1].spans.map { it.style })
    }
}
