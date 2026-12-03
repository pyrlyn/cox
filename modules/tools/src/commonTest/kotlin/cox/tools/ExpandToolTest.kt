package cox.tools

import cox.protocol.ArchiveId
import cox.protocol.ArchivePut
import cox.protocol.CallId
import cox.protocol.SessionId
import cox.protocol.ToolError
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

private suspend fun MapArchive.store(bytes: ByteArray): ArchiveId =
    put(ArchivePut(SessionId.new(), CallId.new(), "echo", subject = null, bytes = bytes))

private fun request(
    id: String,
    lines: String? = null,
): JsonElement =
    buildJsonObject {
        put("id", id)
        if (lines != null) put("lines", lines)
    }

class ExpandToolTest {
    private val tool = ExpandTool()

    @Test
    fun expandReturnsArchivedTextAndLineRanges() =
        runTest {
            val archive = MapArchive()
            val id = archive.store("a\nb\nc\nd".encodeToByteArray())
            val cx = testCx(archive)

            assertEquals("a\nb\nc\nd", tool.output(request(id.toString()), cx).text)
            assertEquals("2\tb\n3\tc", tool.output(request(id.toString(), "2-3"), cx).text)
        }

    @Test
    fun expandRejectsBadAndUnknownIds() =
        runTest {
            val cx = testCx(MapArchive())

            assertEquals(ToolError.Denied("invalid archive id"), tool.failure(request("nope"), cx))
            assertEquals(ToolError.NotFound, tool.failure(request(ArchiveId.new().toString()), cx))
        }

    @Test
    fun expandParseRangeRejectsInvertedAndZero() {
        assertEquals(LineRange(3, 5), parseRange("3-5"))
        assertNull(parseRange("5-3"))
        assertNull(parseRange("0-3"))
        assertNull(parseRange("x"))
    }

    @Test
    fun expandParseRangeToleratesSpacesAndRejectsHalfRanges() {
        assertEquals(LineRange(2, 2), parseRange(" 2 - 2 "))
        assertNull(parseRange("3-"))
        assertNull(parseRange("-3"))
        assertNull(parseRange("3-5-7"))
    }

    @Test
    fun expandIgnoresAMalformedRangeAndReturnsEverything() =
        runTest {
            val archive = MapArchive()
            val id = archive.store("a\nb".encodeToByteArray())

            assertEquals("a\nb", tool.output(request(id.toString(), "5-3"), testCx(archive)).text)
        }

    @Test
    fun expandReplacesInvalidUtf8InsteadOfFailing() =
        runTest {
            val archive = MapArchive()
            val id = archive.store(byteArrayOf('a'.code.toByte(), 0xFF.toByte(), 'b'.code.toByte()))

            assertEquals("a�b", tool.output(request(id.toString()), testCx(archive)).text)
        }

    @Test
    fun selectLinesFollowsRustLinesSemantics() {
        val range = LineRange(1, 9)

        assertEquals("1\ta\n2\t", selectLines("a\n\n", range))
        assertEquals("1\ta\n2\tb", selectLines("a\r\nb\n", range))
        assertEquals("", selectLines("", range))
        assertEquals("2\tb", selectLines("a\nb\nc", LineRange(2, 2)))
    }
}
