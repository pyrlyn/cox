package cox.tools

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NameStatusTest {
    @Test
    fun nulSeparatedRowsAreRead() {
        val rows =
            parseNameStatus("M\u0000src/a.rs\u0000D\u0000gone.txt\u0000A\u0000new file.txt\u0000".encodeToByteArray())
        assertEquals(
            listOf(NameStatus('M', "src/a.rs"), NameStatus('D', "gone.txt"), NameStatus('A', "new file.txt")),
            rows,
        )
        assertTrue(parseNameStatus(ByteArray(0)).isEmpty())
    }
}
