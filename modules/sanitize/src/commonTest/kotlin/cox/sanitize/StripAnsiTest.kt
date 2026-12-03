package cox.sanitize

import kotlin.test.Test
import kotlin.test.assertEquals

class StripAnsiTest {
    @Test
    fun stripAnsiDropsColourOscAndCarriageReturns() {
        val raw = "\u001B[1;32mok\u001B[0m\r\n\u001B]0;title\u0007done\r\n"
        assertEquals("ok\ndone\n", stripAnsi(raw))
    }

    @Test
    fun tabsAndNewlinesStayAndOtherControlsGo() {
        assertEquals("a\tb\nc", stripAnsi("a\tb\u0008\nc\u007F\u0085"))
    }

    @Test
    fun anOscEndedByStringTerminatorAndATwoCharacterEscapeAreDropped() {
        assertEquals("ab", stripAnsi("a\u001B]8;;https://x\u001B\\\u001B7b"))
    }

    // What a command printed is data: unlike sanitize, nothing a reader cannot see is taken out of it.
    @Test
    fun invisibleTextCharactersAreKept() {
        val text = "a​b‮c 漢 😀"
        assertEquals(text, stripAnsi(text))
    }

    @Test
    fun anUnterminatedSequenceEndsAtTheLine() {
        assertEquals("\nnext", stripAnsi("\u001B[12;3\nnext"))
    }
}
