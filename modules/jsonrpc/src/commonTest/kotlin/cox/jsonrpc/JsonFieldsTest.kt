package cox.jsonrpc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class JsonFieldsTest {
    @Test
    fun aMemberOfTheRightTypeIsRead() {
        val fields = json("""{"s":"x","b":true,"o":{"k":1}}""")
        assertEquals("x", fields.text("s"))
        assertEquals(true, fields.flag("b"))
        assertEquals(json("""{"k":1}"""), fields.obj("o"))
    }

    @Test
    fun aMemberOfTheWrongTypeReadsAsAbsent() {
        val fields = json("""{"s":1,"b":"true","o":[1],"n":null}""")
        assertNull(fields.text("s"))
        assertNull(fields.text("n"))
        assertNull(fields.flag("b"))
        assertNull(fields.flag("n"))
        assertNull(fields.obj("o"))
        assertNull(fields.obj("missing"))
    }
}
