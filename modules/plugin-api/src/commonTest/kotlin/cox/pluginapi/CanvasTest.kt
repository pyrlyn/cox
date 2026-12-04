package cox.pluginapi

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun canvasDecl() = CanvasDecl("Weft", "rectangle.on.rectangle", "data-weft-path")

private fun frame(
    id: String,
    html: Int,
) = Frame(id, id, 390u, "x".repeat(html))

class CanvasTest {
    @Test
    fun symbolNamesAreLowercaseAsciiDottedAndBounded() {
        assertTrue(isSymbolName("puzzlepiece.extension"))
        assertTrue(isSymbolName("a".repeat(64)))
        for (bad in listOf("", "Eye", "a b", "a/b", "é", "a".repeat(65))) assertTrue(!isSymbolName(bad), bad)
    }

    @Test
    fun aCanvasDeclChecksTitleSymbolAndAttribute() {
        assertNull(canvasDecl().check())
        assertEquals(CanvasError.Title, canvasDecl().copy(title = "").check())
        assertNull(canvasDecl().copy(title = "é".repeat(64)).check())
        // A character outside the BMP is one character, as it was in the archive.
        assertNull(canvasDecl().copy(title = "\uD83D\uDE00".repeat(64)).check())
        assertEquals(CanvasError.Title, canvasDecl().copy(title = "a".repeat(65)).check())
        assertEquals(CanvasError.Symbol("A"), canvasDecl().copy(symbol = "A").check())
        for (bad in listOf("weft-path", "data-", "data-Weft", "data-a b", "onclick")) {
            assertEquals(CanvasError.SelectAttr(bad), canvasDecl().copy(selectAttr = bad).check(), bad)
        }
        assertNull(canvasDecl().copy(selectAttr = "data-" + "a".repeat(48)).check())
        assertTrue(canvasDecl().copy(selectAttr = "data-" + "a".repeat(49)).check() != null)
    }

    @Test
    fun canvasOutKeepsValidFramesWithinTheLimits() {
        val long = frame("long", 1).copy(title = "t".repeat(100), widthPt = 5000u)
        val narrow = frame("narrow", 1).copy(widthPt = 10u)
        val (kept, dropped) =
            CanvasOut(
                listOf(long, narrow, frame("Bad", 1), frame("long", 1), frame("big", MAX_FRAME_HTML + 1)),
            ).capped()
        assertEquals(listOf("long", "narrow"), kept.frames.map { it.id })
        assertEquals(80, kept.frames[0].title.length)
        assertEquals(2560u, kept.frames[0].widthPt)
        assertEquals(200u, kept.frames[1].widthPt)
        assertEquals(
            listOf(CanvasError.FrameId("Bad"), CanvasError.DuplicateFrame("long"), CanvasError.FrameTooLarge("big")),
            dropped,
        )
    }

    @Test
    fun canvasOutCapsTheFrameCountAndTheTotalSize() {
        val many = CanvasOut((0 until MAX_CANVAS_FRAMES + 3).map { frame("f$it", 1) })
        val (kept, dropped) = many.capped()
        assertEquals(MAX_CANVAS_FRAMES, kept.frames.size)
        assertEquals(listOf(CanvasError.TooManyFrames), dropped)

        val heavy = CanvasOut((0 until 5).map { frame("f$it", MAX_FRAME_HTML) })
        val (fit, refused) = heavy.capped()
        assertEquals(4, fit.frames.size)
        assertEquals(listOf(CanvasError.CanvasTooLarge("f4")), refused)
    }

    @Test
    fun aTitleIsCutByCharactersNotByUtf16Units() {
        val title = "\uD83D\uDE00".repeat(100)
        val (kept, _) = CanvasOut(listOf(frame("a", 1).copy(title = title))).capped()
        assertEquals(80, kept.frames[0].title.codePointLength())
        assertTrue(kept.frames[0].title.endsWith("\uDE00"))
    }

    @Test
    fun aSelectionNeedsAFrameIdAndAPlainBoundedValue() {
        fun select(
            frame: String,
            value: String,
        ) = CanvasSelect(frame, value).check()
        assertNull(select("home", "screen#home/button#save"))
        assertNull(select("home", "é".repeat(256)))
        val bad =
            listOf(
                "home" to "",
                "home" to "a".repeat(257),
                "home" to "a\u001b[31m",
                "home" to "line\nbreak",
                "../home" to "a",
            )
        for ((frame, value) in bad) assertEquals(CanvasError.Selection, select(frame, value), value)
    }

    @Test
    fun anAttachmentCutsTheNameAndRefusesLongText() {
        val attach = CanvasAttach("n".repeat(100), "t".repeat(MAX_ATTACH_TEXT)).capped()
        assertEquals(80, attach?.name?.length)
        assertNull(CanvasAttach("n", "t".repeat(MAX_ATTACH_TEXT + 1)).capped())
    }

    @Test
    fun htmlIsMeasuredInBytesNotCharacters() {
        // 'é' is two bytes, so half the cap in characters is already the whole cap.
        val frames = CanvasOut(listOf(frame("a", 0).copy(html = "é".repeat(MAX_FRAME_HTML / 2 + 1))))
        assertEquals(listOf(CanvasError.FrameTooLarge("a")), frames.capped().second)
    }

    @Test
    fun errorsReadTheWayTheArchivesDid() {
        assertEquals("canvas title must be 1-64 characters", CanvasError.Title.message)
        assertEquals("canvas has more than 12 frames; the rest are dropped", CanvasError.TooManyFrames.message)
        assertEquals("frame id \"Bad\" is not 1-64 of [a-z0-9_.-]", CanvasError.FrameId("Bad").message)
        assertEquals("canvas attachment is over 8 KiB", CanvasError.AttachTooLarge.message)
    }
}
