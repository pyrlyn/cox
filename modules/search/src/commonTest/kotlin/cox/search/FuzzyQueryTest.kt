package cox.search

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun score(
    query: String,
    text: String,
    paths: Boolean = false,
): Int = assertNotNull(FuzzyQuery(query, paths).score(text), "$query should match $text").score

class FuzzyQueryTest {
    @Test
    fun scoreReportsTheMatchedCharactersInOrderOnce() {
        val matched = assertNotNull(FuzzyQuery("rev re", paths = false).score("Review changes")).indices
        assertEquals(listOf(0, 1, 2), matched)
    }

    @Test
    fun aQueryThatDoesNotMatchScoresNothing() {
        assertNull(FuzzyQuery("zzqx", paths = false).score("Review changes"))
    }

    @Test
    fun offsetsCountCharactersNotBytes() {
        assertEquals(listOf(2, 3, 4), FuzzyQuery("rev", paths = false).score("é review")?.indices)
    }

    @Test
    fun aCombiningMarkBelongsToTheCharacterBeforeIt() {
        assertEquals(listOf(2, 3, 4), FuzzyQuery("rev", paths = false).score("é review")?.indices)
    }

    @Test
    fun aLowerCaseQueryIgnoresCaseAndAnUpperCaseOneDoesNot() {
        assertNotNull(FuzzyQuery("readme", paths = false).score("README.md"))
        assertNull(FuzzyQuery("ReadMe", paths = false).score("README.md"))
        assertNotNull(FuzzyQuery("README", paths = false).score("README.md"))
    }

    @Test
    fun theBestAlignmentIsChosenNotTheFirst() {
        // A greedy match takes the `a` of `bar`; the best one takes the word start of `auth`.
        assertEquals(listOf(4, 5, 6, 7), FuzzyQuery("auth", paths = true).score("bar/auth")?.indices)
    }

    @Test
    fun aContiguousRunBeatsScatteredCharacters() {
        assertTrue(score("auth", "src/auth.rs", paths = true) > score("auth", "src/a_u_t_h.rs", paths = true))
    }

    @Test
    fun aWordStartBeatsTheMiddleOfAWord() {
        assertTrue(score("handler", "src/handler.rs", paths = true) > score("handler", "src/xhandler.rs", paths = true))
    }

    @Test
    fun aCamelCaseHumpCountsAsAWordStart() {
        assertTrue(score("fb", "FooBar") > score("fb", "Foobar"))
    }

    @Test
    fun atomsMustAllMatchAndTheirScoresAdd() {
        val both = score("auth handler", "src/auth/handler.rs", paths = true)
        assertTrue(both > score("auth", "src/auth/handler.rs", paths = true))
        assertNull(FuzzyQuery("auth zzz", paths = true).score("src/auth/handler.rs"))
    }

    @Test
    fun theFzfMarksAnchorNegateAndAskForSubstrings() {
        val query = { text: String -> FuzzyQuery(text, paths = false) }
        assertNotNull(query("^src").score("src/main.rs"))
        assertNull(query("^main").score("src/main.rs"))
        assertNotNull(query(".rs$").score("src/main.rs"))
        assertNull(query("src$").score("src/main.rs"))
        assertNull(query("'smn").score("src/main.rs"))
        assertNotNull(query("smn").score("src/main.rs"))
        assertNull(query("!main").score("src/main.rs"))
        assertNotNull(query("!test").score("src/main.rs"))
        assertNotNull(query("^src/main.rs$").score("src/main.rs"))
        assertNotNull(query("\\^x").score("a^x"))
    }

    @Test
    fun anEscapedSpaceStaysInsideOneAtom() {
        assertNull(FuzzyQuery("a\\ b", paths = false).score("ab"))
        assertNotNull(FuzzyQuery("a\\ b", paths = false).score("a b"))
    }

    @Test
    fun anInverseAtomAddsNoIndices() {
        assertEquals(listOf(0, 1, 2), FuzzyQuery("src !zzz", paths = false).score("src/main.rs")?.indices)
    }
}
