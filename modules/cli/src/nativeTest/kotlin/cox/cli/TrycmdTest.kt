package cox.cli

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The matcher the fixture cases are held to, held to trycmd's own rules. */
class TrycmdTest {
    @Test
    fun aLiteralLineMatchesOnlyItself() {
        assertTrue(trycmdMatches("hello\n", "hello\n"))
        assertFalse(trycmdMatches("hello\n", "hello!\n"))
        assertFalse(trycmdMatches("hello\n", "hello\nmore\n"))
    }

    @Test
    fun bracketDotsStandForAnyTextOnOneLine() {
        assertTrue(trycmdMatches("""{"session":"[..]","n":[..]}""", """{"session":"01J","n":12}"""))
        assertTrue(trycmdMatches("a[..]", "a"))
        assertFalse(trycmdMatches("a[..]b", "a\nb"))
        // A pattern's other characters are literal, regex ones included.
        assertFalse(trycmdMatches("a.c", "abc"))
    }

    @Test
    fun anEllipsisLineStandsForAnyNumberOfLines() {
        assertTrue(trycmdMatches("first\n...\nlast\n", "first\nlast\n"))
        assertTrue(trycmdMatches("first\n...\nlast\n", "first\nx\ny\nlast\n"))
        assertFalse(trycmdMatches("first\n...\nlast\n", "first\nx\n"))
    }

    @Test
    fun emptyOutputIsNoLines() {
        assertTrue(trycmdMatches("", ""))
        assertFalse(trycmdMatches("", "x\n"))
    }
}
