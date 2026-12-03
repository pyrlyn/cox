package cox.provider

import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class SseTest {
    @Test
    fun namedEventsAreSeparatedByBlankLines() {
        val body = "event: message_start\ndata: {\"a\":1}\n\nevent: message_stop\ndata: {}\n\n"

        assertEquals(
            listOf(SseFrame("message_start", "{\"a\":1}"), SseFrame("message_stop", "{}")),
            parseSse(body),
        )
    }

    @Test
    fun severalDataLinesAreJoinedWithANewline() {
        assertEquals(
            listOf(SseFrame("x", "line one\nline two")),
            parseSse("event: x\ndata: line one\ndata: line two\n\n"),
        )
    }

    @Test
    fun aFrameWithNoEventLineHasNoName() {
        assertEquals(listOf(SseFrame(null, "bare")), parseSse("data: bare\n\n"))
        assertEquals(listOf(SseFrame(null, "typed")), parseSse("event: message\ndata: typed\n\n"))
    }

    @Test
    fun theNewestIdStaysOnLaterFrames() {
        val frames = parseSse("event: a\nid: 7-0\ndata: x\n\nevent: b\ndata: y\n\n")

        assertEquals(listOf(SseFrame("a", "x", "7-0"), SseFrame("b", "y", "7-0")), frames)
    }

    @Test
    fun commentsUnknownFieldsAndEmptyFramesAreSkipped() {
        val body = ": keep-alive\n\nretry: 3000\n\nevent: only-a-name\n\nwhatever\ndata: kept\n\n"

        assertEquals(listOf(SseFrame(null, "kept")), parseSse(body))
    }

    @Test
    fun onlyOneLeadingSpaceOfAValueIsDropped() {
        assertEquals(listOf(SseFrame(null, " two")), parseSse("data:  two\n\n"))
        assertEquals(listOf(SseFrame(null, "none")), parseSse("data:none\n\n"))
        assertEquals(listOf(SseFrame(null, "")), parseSse("data\n\n"))
    }

    @Test
    fun everyLineEndingTheStandardAllowsEndsALine() {
        val want = listOf(SseFrame("a", "x"), SseFrame("b", "y"))

        assertEquals(want, parseSse("event: a\r\ndata: x\r\n\r\nevent: b\r\ndata: y\r\n\r\n"))
        assertEquals(want, parseSse("event: a\rdata: x\r\revent: b\rdata: y\r\r"))
    }

    @Test
    fun aByteOrderMarkAtTheStartIsNotPartOfTheFirstField() {
        assertEquals(listOf(SseFrame(null, "x")), parseSse(Char(0xFEFF) + "data: x\n\n"))
    }

    @Test
    fun aFrameTheStreamEndedInsideIsDropped() {
        assertEquals(listOf(SseFrame(null, "whole")), parseSse("data: whole\n\ndata: cut"))
        assertEquals(emptyList(), parseSse("data: no blank line\n"))
    }

    // The network cuts a body anywhere: inside a line, between a carriage return and its line feed, inside one
    // character. Every cut must give the frames of the whole body.
    @Test
    fun aBodyCutAnywhereGivesTheSameFrames() {
        val body = "event: délta\r\ndata: {\"text\":\"héllo — 日本語\"}\r\n\r\nid: 9\ndata: a\ndata: b\n\n"
        val bytes = body.encodeToByteArray()
        val whole = parseSse(body)
        assertEquals(2, whole.size)

        for (cut in 1 until bytes.size) {
            val parser = SseParser()
            val frames = parser.feed(bytes.copyOfRange(0, cut)) + parser.feed(bytes.copyOfRange(cut, bytes.size))

            assertEquals(whole, frames, "cut at byte $cut")
        }
        val parser = SseParser()
        assertEquals(whole, bytes.flatMap { parser.feed(byteArrayOf(it)) }, "one byte at a time")
    }

    @Test
    fun aStreamedBodyGivesItsFramesAsTheyComplete() =
        runTest {
            val chunks = listOf("data: on", "e\n\ndata: two\n", "\n").map { it.encodeToByteArray() }

            val frames = flowOf(*chunks.toTypedArray()).sseFrames().toList()

            assertEquals(listOf(SseFrame(null, "one"), SseFrame(null, "two")), frames)
        }
}
