package cox.cli

import cox.protocol.ItemKind
import cox.protocol.ToolResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

private const val LONG_RESULT_LINES = 10

/** The archive's unit tests of `plain.rs`, and the screen's rule that a prompt is never moved back to. */
class PlainTextTest {
    private fun result(
        ok: Boolean,
        visible: String,
    ) = ToolResult(ok = ok, visible = visible, bytes = 0, durationMs = 0)

    @Test
    fun anEmptySignedThinkingItemIsNotPrinted() {
        fun thinking(
            text: String,
            signature: String?,
        ) = ItemKind.Thinking(text, signature)
        assertNull(PlainText.buffered(thinking("", "sig"), fullThinking = true))
        assertEquals("thinking" to "", PlainText.buffered(thinking("", null), fullThinking = true))
        assertEquals("thinking" to "why", PlainText.buffered(thinking("why", "sig"), fullThinking = true))
        assertNull(PlainText.buffered(thinking("why", null), fullThinking = false))
    }

    @Test
    fun aMarkdownTableReadsAsHeaderValueRows() {
        val text = "Files:\n| file | state |\n|:---|---:|\n| a.txt | new |\n| b.rs | edited |\nend"
        assertEquals("Files:\nfile: a.txt; state: new\nfile: b.rs; state: edited\nend", PlainText.flattenTables(text))
    }

    @Test
    fun pipeLinesWithoutARuleAreLeftAlone() {
        val text = "| not a table\nplain"
        assertEquals(text, PlainText.flattenTables(text))
    }

    @Test
    fun aLongToolResultShowsItsHeadAndTailOnly() {
        val visible = (1..LONG_RESULT_LINES).joinToString("\n") { "line $it" }
        val (label, rest) = PlainText.resultLines(result(true, visible))
        assertEquals("ok, 10 lines", label)
        assertEquals(
            listOf("  line 1", "  line 2", "  line 3", "  (4 more lines)", "  line 8", "  line 9", "  line 10"),
            rest,
        )
    }

    @Test
    fun aToolResultsEscapeSequencesAreStripped() {
        val (label, rest) = PlainText.resultLines(result(false, "\u001b[2J\u001b[Hboom"))
        assertEquals("failed, 1 line", label)
        assertEquals(listOf("  boom"), rest)
    }

    @Test
    fun aLineUnderAPromptEndsItsLineAndBringsThePromptBack() {
        val console = RecordingConsole()
        val screen = PlainScreen(console)
        screen.prompt("you: ")
        screen.line("notice", "hi")
        screen.answered("go", echo = true)
        screen.line("cox", "ok")
        screen.close()
        assertEquals("\u0007you: \nnotice: hi\nyou: go\ncox: ok\n", console.raw.toString())
    }
}
