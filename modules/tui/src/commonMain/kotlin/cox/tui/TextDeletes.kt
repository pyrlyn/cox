package cox.tui

/** Backspace: the selection if there is one, else the character before the cursor, else the line break before it. */
public fun TextArea.deleteChar(): Boolean {
    val (row, col) = cursor
    return when {
        deleteSelection(yank = false) -> {
            true
        }

        col == 0 -> {
            deleteNewline()
        }

        else -> {
            val at = Pos(row, col - 1)
            val removed = text.remove(at, cursor)
            val before = cursor
            cursor = at
            record(Edit(insert = false, at = at, text = removed, before = before, after = at, single = true))
            true
        }
    }
}

/** Delete: the selection if there is one, else the character after the cursor, else the line break after it. */
public fun TextArea.deleteNextChar(): Boolean =
    deleteSelection(yank = false) ||
        afterCursor()?.let {
            cursor = it
            // A forward delete is not part of a backspace run.
            history.breakRun()
            deleteChar()
        } == true

private fun TextArea.afterCursor(): Pos? {
    val (row, col) = cursor
    return when {
        col < text.length(row) -> Pos(row, col + 1)
        row + 1 < text.rows.size -> Pos(row + 1, 0)
        else -> null
    }
}

/** Joins the line at the cursor to the one above it. */
internal fun TextArea.deleteNewline(): Boolean {
    val row = cursor.row
    if (row == 0) return false
    val at = Pos(row - 1, text.length(row - 1))
    text.remove(at, Pos(row, 0))
    cursor = at
    record(Edit(insert = false, at = at, text = listOf("", ""), before = Pos(row, 0), after = at))
    return true
}

/** Removes [count] characters from [col] of the cursor's line, yanking them; `false` when there are none. */
private fun TextArea.deletePiece(
    col: Int,
    count: Int,
): Boolean {
    val end = (col + count).coerceAtMost(text.length(cursor.row))
    if (count <= 0 || col >= end) return false
    deleteRange(Pos(cursor.row, col), Pos(cursor.row, end), yank = true)
    return true
}

/** `Ctrl+K`: the rest of the line, or the line break when the cursor is at its end. */
public fun TextArea.deleteLineByEnd(): Boolean =
    deleteSelection(yank = false) || deletePiece(cursor.col, Int.MAX_VALUE - cursor.col) || deleteNextChar()

/** `Ctrl+J`: the line up to the cursor, or the line break before it when the cursor is at its start. */
public fun TextArea.deleteLineByHead(): Boolean =
    deleteSelection(yank = false) || deletePiece(0, cursor.col) || deleteNewline()

/** `Ctrl+W`: back to the start of the word. */
public fun TextArea.deleteWord(): Boolean {
    if (deleteSelection(yank = false)) return true
    val (row, col) = cursor
    val start = Words.startBackward(text.chars(row), col)
    return when {
        start != null -> deletePiece(start, col - start)
        col > 0 -> deletePiece(0, col)
        else -> deleteNewline()
    }
}

/** `Alt+D`: forward to the end of the word, or the line break when the cursor is at the line's end. */
public fun TextArea.deleteNextWord(): Boolean {
    if (deleteSelection(yank = false)) return true
    val (row, col) = cursor
    val end = Words.exclusiveEndForward(text.chars(row), col) ?: text.length(row)
    return when {
        end > col -> {
            deletePiece(col, end - col)
        }

        row + 1 < text.rows.size -> {
            cursor = Pos(row + 1, 0)
            deleteNewline()
        }

        else -> {
            false
        }
    }
}
