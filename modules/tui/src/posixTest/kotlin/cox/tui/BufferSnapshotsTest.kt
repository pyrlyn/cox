package cox.tui

import tessera.core.Buffer
import tessera.core.Canvas
import tessera.core.Color
import tessera.core.Rect
import tessera.core.Style
import kotlin.test.Test
import kotlin.test.assertEquals

class BufferSnapshotsTest {
    private fun buffer(
        width: Int,
        vararg rows: String,
    ): Buffer {
        val buffer = Buffer(width, rows.size)
        val canvas = Canvas(buffer, Rect(0, 0, width, rows.size))
        rows.forEachIndexed { y, row -> canvas.text(0, y, row) }
        return buffer
    }

    /** The archive's status-line share snapshot, drawn cell by cell, is the same text byte for byte. */
    @Test
    fun theDebugFormMatchesAnArchiveSnapshot() {
        val dim = Style(dim = true)
        val frame = Buffer(60, 1)
        frame.fill(Rect(0, 0, 60, 1), style = dim)
        Canvas(frame, Rect(0, 0, 60, 1)).text(0, 0, "sonnet-5 · ctx ▰▰▰▱▱ 7% · \$0.00/5 · [default]", dim)
        for (x in 15..17) frame.patchStyle(x, 0, Style(fg = Color.Magenta))
        val fixture = InstaSnapshot.fixture("unit/cox_tui__status__tests__ctx_share_dark.snap")
        assertEquals(fixture.body, BufferSnapshots.debug(frame))
    }

    @Test
    fun thePlainFormTrimsRowsAndBlanksWhatAWideCharacterCovers() {
        assertEquals("a中 b\n\nend", BufferSnapshots.plain(buffer(8, "a中b  ", "", "end")))
        assertEquals("", BufferSnapshots.plain(Buffer(0, 0)))
    }

    @Test
    fun theDebugFormNotesCoveredCellsAndEveryStyleChange() {
        val frame = buffer(4, "中\"x", "ab")
        frame.setCell(0, 1, "a", Style(fg = Color.Indexed(208), bold = true, reverse = true))
        frame.setCell(1, 1, "b", Style(bg = Color.Rgb(1, 2, 3), italic = true, strikethrough = true))
        val expected =
            """
            Buffer {
                area: Rect { x: 0, y: 0, width: 4, height: 2 },
                content: [
                    "中"x", // hidden by multi-width symbols: [(1, " ")]
                    "ab  ",
                ],
                styles: [
                    x: 0, y: 0, fg: Reset, bg: Reset, underline: Reset, modifier: NONE,
                    x: 0, y: 1, fg: Indexed(208), bg: Reset, underline: Reset, modifier: BOLD | REVERSED,
                    x: 1, y: 1, fg: Reset, bg: Rgb(1, 2, 3), underline: Reset, modifier: ITALIC | CROSSED_OUT,
                    x: 2, y: 1, fg: Reset, bg: Reset, underline: Reset, modifier: NONE,
                ]
            }
            """.trimIndent()
        assertEquals(expected, BufferSnapshots.debug(frame))
    }

    @Test
    fun anEmptyBufferHasNoContent() {
        assertEquals(
            "Buffer {\n    area: Rect { x: 0, y: 0, width: 0, height: 0 }\n}",
            BufferSnapshots.debug(Buffer(0, 0)),
        )
    }
}
