package cox.glob

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Utf8OrderTest {
    @Test
    fun aCharacterBeyondTheBasicPlaneSortsAfterEveryCharacterInIt() {
        val replacement = "�"
        val face = "😀"
        assertTrue(replacement > face, "UTF-16 units put the surrogate pair first")
        assertEquals(listOf(replacement, face), listOf(face, replacement).sortedWith(Utf8Order))
    }

    @Test
    fun aPrefixSortsFirstAndEqualTextIsEqual() {
        assertEquals(listOf("a", "a.txt", "a/b"), listOf("a/b", "a.txt", "a").sortedWith(Utf8Order))
        assertEquals(0, Utf8Order.compare("src/main.rs", "src/main.rs"))
    }
}
