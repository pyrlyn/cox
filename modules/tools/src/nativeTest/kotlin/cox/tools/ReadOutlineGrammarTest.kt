package cox.tools

import cox.syntax.Outlines
import cox.syntax.TreeSitterParser
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private const val FIXTURE = "large.rs"
private const val FIXTURE_LINES = 1000
private const val MAX_OUTLINE_LINES = 120
private const val PUB_FN = "pub fn "

/** The outline of a long file over the real Rust grammar: short, and every public function with its line span. */
class ReadOutlineGrammarTest {
    private val swap = Swap()
    private val tool = ReadTool(swap.files, Outlines(TreeSitterParser))

    @Test
    fun readOutlineOf1000LineRustFixtureIsShortAndListsEveryPubFn() =
        runTest {
            val source = OutlineFixtures.files.getValue(FIXTURE)
            assertEquals(FIXTURE_LINES, textLines(source).size, "the fixture is $FIXTURE_LINES lines")
            val names =
                source
                    .lines()
                    .map { it.trimStart() }
                    .filter { it.startsWith(PUB_FN) }
                    .map {
                        it
                            .removePrefix(PUB_FN)
                            .substringBefore('(')
                            .substringBefore('<')
                            .trim()
                    }
            assertTrue(names.isNotEmpty(), "the fixture declares public functions")
            swap.file(FIXTURE, source)

            val out = tool.output(read(FIXTURE, "mode" to "outline"), swap.cx())

            val rows = out.text.lines()
            assertTrue(rows.size < MAX_OUTLINE_LINES, "the outline was ${rows.size} lines:\n${out.text}")
            for (name in names) {
                val row = assertNotNull(rows.find { "$PUB_FN$name" in it }, "the outline misses `$PUB_FN$name`")
                assertTrue(hasSpan(row), "the row of $name has no end line: $row")
            }
        }

    // `12-34: signature`: both ends of the span are there and are numbers.
    private fun hasSpan(row: String): Boolean {
        val span = row.substringBefore(": ", "")
        val ends = span.split('-')
        return ends.size == 2 && ends.all { end -> end.isNotEmpty() && end.all { it in '0'..'9' } }
    }
}
