package cox.render

import cox.syntax.TreeSitterHighlights
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The archive's reads of a TSX file and a Dockerfile, coloured by the real grammars rather than a script. */
class TreeSitterHighlightingTest {
    private val look = look().copy(highlighter = SyntaxHighlighter(TreeSitterHighlights))

    private fun lines(
        path: String,
        content: String,
    ) = highlightLines(assertNotNull(fileToken(path)), content.trimEnd('\n').split('\n'), look)

    @Test
    fun aTsxReadIsHighlighted() {
        val lines = lines("example.tsx", "export const Button = () => {\n  return <button>Click me</button>;\n};\n")
        assertTrue(lines.any { it.spans.size > 2 }, "$lines")
    }

    @Test
    fun aDockerfileReadIsHighlighted() {
        val content = "FROM rust:latest\nRUN apt-get update\nCOPY . /app\nWORKDIR /app\nRUN cargo build\n"
        val lines = lines("Dockerfile", content)
        assertEquals(content.trimEnd('\n').split('\n'), lines.texts())
        assertTrue(lines.any { it.spans.size > 2 }, "$lines")
    }

    @Test
    fun aKeywordTakesTheOceanPurple() {
        val fn = lines("main.rs", "fn main() {}").single().spans.first()
        assertEquals("fn", fn.text)
        assertEquals(Color.Rgb(180, 142, 173), fn.style.fg)
    }

    @Test
    fun aStringSpanningRowsKeepsItsColourOnEach() {
        val lines = lines("a.py", "x = \"\"\"one\ntwo\"\"\"\n")
        assertEquals(
            SyntaxTheme.DARK.color("string"),
            lines[1]
                .spans
                .single()
                .style.fg,
        )
    }
}
