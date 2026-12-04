package cox.tools

import kotlin.test.Test
import kotlin.test.assertEquals

class SimilarityTest {
    @Test
    fun similarityIsTwiceTheSharedCharactersOverTheTotal() {
        assertEquals(1.0, similarity("", ""))
        assertEquals(1.0, similarity("abcd", "abcd"))
        assertEquals(0.0, similarity("ab", "cd"))
        assertEquals(8.0 / 9, similarity("betaa", "beta"))
    }
}
