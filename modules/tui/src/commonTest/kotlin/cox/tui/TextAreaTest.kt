package cox.tui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class TextAreaTest {
    private var now = 0L
    private val area = TextArea { now }

    private fun type(text: String) = TextLines.codePoints(text).forEach(area::insertChar)

    @Test
    fun typingRunsOfOneKindUndoTogetherWhileCoalescing() {
        area.undoCoalescing = true
        type("one two")
        area.undo()
        assertEquals(listOf("one "), area.lines, "the word and the space before it form one run")
        area.undo()
        assertEquals(listOf(""), area.lines)
        assertFalse(area.undo())
        area.redo()
        assertEquals(listOf("one "), area.lines)
        assertEquals(Pos(0, 4), area.cursor)
    }

    @Test
    fun aPauseOrAMoveEndsTheRun() {
        area.undoCoalescing = true
        type("ab")
        now += 1_000
        type("cd")
        area.undo()
        assertEquals(listOf("ab"), area.lines)
        area.moveCursor(CursorMove.Head)
        type("x")
        area.undo()
        assertEquals(listOf("ab"), area.lines)
    }

    @Test
    fun withoutCoalescingEachCharacterIsItsOwnStep() {
        type("ab")
        area.undo()
        assertEquals(listOf("a"), area.lines)
    }

    @Test
    fun selectionCopiesCutsAndPastes() {
        area.insertStr("hello world")
        area.moveCursor(CursorMove.Head)
        area.startSelection()
        area.moveCursor(CursorMove.WordEnd)
        area.moveCursor(CursorMove.Forward)
        area.cut()
        assertEquals(listOf(" world"), area.lines)
        assertEquals("hello", area.yankText)
        area.moveCursor(CursorMove.End)
        area.paste()
        assertEquals(listOf(" worldhello"), area.lines)
    }

    @Test
    fun insertStrSplitsLinesAndDropsCarriageReturns() {
        area.insertStr("a\r\nb\nc")
        assertEquals(listOf("a", "b", "c"), area.lines)
        assertEquals(Pos(2, 1), area.cursor)
        area.deleteLineByHead()
        assertEquals(listOf("a", "b", ""), area.lines)
    }
}
