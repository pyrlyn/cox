package cox.syntax

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class GrammarTest {
    @Test
    fun aLanguageNameAnExtensionAndAFileNameNameTheGrammar() {
        assertEquals(Grammar.RUST, Grammar.forToken("rust"))
        assertEquals(Grammar.RUST, Grammar.forToken("rs"))
        assertEquals(Grammar.DOCKERFILE, Grammar.forToken("Dockerfile"))
        assertEquals(Grammar.TSX, Grammar.forToken("js"))
        assertEquals(Grammar.TYPESCRIPT, Grammar.forToken("TS"))
    }

    @Test
    fun anUnknownTokenHasNoGrammar() {
        assertNull(Grammar.forToken("cobol"))
        assertNull(Grammar.forToken(""))
    }
}
