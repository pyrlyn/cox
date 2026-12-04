package cox.memory

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val HEADER = "Memory index:\n"

private fun entry(name: String) = Entry(name, "Fact $name for the budget test.")

// A line long enough that the "more" line is cheaper than a second entry.
private fun wide(name: String) = Entry(name, "detail $name ${"x".repeat(180)}")

private fun line(entry: Entry) = "- ${entry.name}: ${entry.description}\n"

private fun facts(count: Int) = (0 until count).map { entry("fact-${it.toString().padStart(2, '0')}") }

/** Ported from the archive's `cox-ext` memory index tests. */
class IndexTextTest {
    private val three = listOf(wide("alpha"), wide("bravo"), wide("charlie"))

    @Test
    fun fortyFactsFitTheDefaultBudget() {
        val text = indexText(facts(40), 800)
        assertTrue(estimateTokens(text) <= 800, text)
        facts(40).forEach { assertTrue(it.name in text, "all 40 fit") }
    }

    @Test
    fun theTextStopsAtTheBudget() {
        val text = indexText(facts(100), 100)
        assertTrue(estimateTokens(text) <= 100)
        assertFalse("fact-99" in text, "tail cut off")
    }

    @Test
    fun aBudgetForOneOfThreeNamesTheTwoLeftOut() {
        val one = HEADER + line(three[0])
        val more = "… 2 more; memory_search to read them\n"
        val budget = estimateTokens(one) + estimateTokens(more)
        assertTrue(
            budget < estimateTokens(one) + estimateTokens(line(three[1])),
            "the line fits where an entry does not",
        )
        val text = indexText(three, budget)
        assertEquals(one + more, text)
        assertTrue(estimateTokens(text) <= budget)
    }

    @Test
    fun aBudgetForEveryEntryHasNoMoreLine() {
        var full = HEADER
        var budget = 0
        three.forEach {
            budget = estimateTokens(full) + estimateTokens(line(it))
            full += line(it)
        }
        assertEquals(full, indexText(three, budget))
    }

    @Test
    fun aZeroBudgetIsTheHeaderAndABudgetUnderTheHeaderIsTheMoreLineAlone() {
        assertEquals(HEADER, indexText(three, 0))
        assertEquals("… 3 more; memory_search to read them\n", indexText(three, estimateTokens(HEADER) - 1))
    }

    @Test
    fun theMoreLineTakesTheLastKeptEntrysPlaceWhenItDoesNotFitBesideIt() {
        val one = HEADER + line(three[0])
        val budget = estimateTokens(one) + estimateTokens(line(three[1]))
        val besideTwo = "… 1 more; memory_search to read them\n"
        assertTrue(estimateTokens(one + line(three[1])) + estimateTokens(besideTwo) > budget)
        val text = indexText(three, budget)
        assertEquals(one + "… 2 more; memory_search to read them\n", text)
        assertTrue(estimateTokens(text) <= budget)
    }
}
