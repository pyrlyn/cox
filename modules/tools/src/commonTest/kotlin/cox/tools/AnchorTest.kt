package cox.tools

import cox.protocol.ToolError
import cox.protocol.ToolException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

private fun refusal(block: () -> Unit): String {
    val error = assertFailsWith<ToolException> { block() }.error
    return (error as ToolError.Denied).why
}

class AnchorTest {
    @Test
    fun hashIgnoresWhitespaceLayoutButNotContent() {
        assertEquals(lineHash("    let  x = 1;"), lineHash("\tlet x = 1;  "))
        assertNotEquals(lineHash("let x = 1;"), lineHash("let x = 2;"))
        assertEquals(3, lineHash("a").length)
    }

    @Test
    fun hashIsTheFirstFourDigestBytesModuloTheBuckets() {
        // SHA-256("a") opens with ca978112 and SHA-256("") with e3b0c442; the codes follow from those by hand.
        assertEquals("nyo", lineHash("a"))
        assertEquals("ofy", lineHash("   "))
    }

    @Test
    fun anchorsParseOnlyInThePrintedShape() {
        assertEquals(12 to "abc", parseAnchor("12:abc"))
        for (bad in listOf("", "abc", "0:abc", "1:ab", "1:ABC", "x:abc", "1:abcd", "-1:abc")) {
            assertFailsWith<ToolException>(bad) { parseAnchor(bad) }
        }
    }

    @Test
    fun emptyReplaceDeletesTheLine() {
        val anchor = "2:${lineHash("b")}"
        assertEquals("a\nc\n", applyAnchors("a\nb\nc\n", listOf(AnchorOp.Replace(anchor, ""))))
    }

    @Test
    fun sameLineReplaceAndInsertAfterBothApply() {
        val anchor = "1:${lineHash("a")}"
        val ops = listOf(AnchorOp.Replace(anchor, "A"), AnchorOp.InsertAfter(anchor, "a2"))
        assertEquals("A\na2\nb\n", applyAnchors("a\nb\n", ops))
    }

    @Test
    fun twoOpsOnOneLineOfTheSameKindAreRejected() {
        val anchor = "1:${lineHash("a")}"
        val why = refusal { applyAnchors("a\n", listOf(AnchorOp.Replace(anchor, "x"), AnchorOp.Replace(anchor, "y"))) }
        assertEquals("two `replace` ops target line 1; merge them into one", why)
    }

    @Test
    fun linePastTheEndIsStaleWithTheFileLength() {
        val why = refusal { applyAnchors("a\n", listOf(AnchorOp.Replace("5:aaa", "x"))) }
        assertTrue("past the end of the file (1 lines)" in why, why)
    }

    @Test
    fun emptyBatchIsRejected() {
        assertEquals(
            "`ops` is empty; pass at least one {op, anchor, content}",
            refusal { applyAnchors("a\n", emptyList()) },
        )
    }
}
