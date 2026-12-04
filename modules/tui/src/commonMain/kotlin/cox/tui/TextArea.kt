package cox.tui

/**
 * The editable text under the composer: lines, a cursor, a selection, a yank buffer and an undo history. It ports the
 * behaviour of the archive's text area (tui-textarea) that the composer and vim keys rely on, so the archive's vim
 * tables hold; drawing it is the view's job. [clock] (milliseconds) decides when a typing run ends.
 */
public class TextArea(
    clock: () -> Long = monotonicMillis(),
) {
    internal val text: TextLines = TextLines()
    internal val history: TextHistory = TextHistory(clock)

    /** Where the selection started; `null` when nothing is selected. */
    internal var selectionStart: Pos? = null

    /** The yank buffer, as lines without their newlines. */
    internal var yank: List<String> = listOf("")

    /** The cursor. */
    public var cursor: Pos = Pos(0, 0)
        internal set

    /** The text, one string per line. */
    public val lines: List<String> get() = text.rows.toList()

    /**
     * With coalescing on, typed characters of one kind form one undo step (vim's insert session). Setting it ends
     * the current run either way, so the next insert undoes on its own.
     */
    public var undoCoalescing: Boolean = false
        set(value) {
            field = value
            history.breakRun()
        }

    internal fun record(edit: Edit) {
        history.push(edit, undoCoalescing)
    }

    /** Types [c] at the cursor, over the selection if there is one; a newline splits the line. */
    public fun insertChar(c: String) {
        if (c == "\n" || c == "\r") return insertNewline()
        deleteSelection(yank = false)
        val at = cursor
        cursor = text.insert(at, listOf(c))
        record(Edit(insert = true, at = at, text = listOf(c), before = at, after = cursor, single = true))
    }

    /** Inserts [s] at the cursor, over the selection if there is one. A `\r` before a newline is dropped. */
    public fun insertStr(s: String): Boolean {
        val replaced = deleteSelection(yank = false)
        val chunk = s.split('\n').map { it.removeSuffix("\r") }
        if (chunk.size == 1 && chunk.first().isEmpty()) return replaced
        val at = cursor
        cursor = text.insert(at, chunk)
        record(Edit(insert = true, at = at, text = chunk, before = at, after = cursor))
        return true
    }

    /** Splits the line at the cursor. */
    public fun insertNewline() {
        deleteSelection(yank = false)
        val at = cursor
        cursor = text.insert(at, listOf("", ""))
        record(Edit(insert = true, at = at, text = listOf("", ""), before = at, after = cursor))
    }

    /** Removes [from] to [to] (`from <= to`) and leaves the cursor at [from]; with [yank] the text is yanked. */
    internal fun deleteRange(
        from: Pos,
        to: Pos,
        yank: Boolean,
    ) {
        val removed = text.remove(from, to)
        if (yank) this.yank = removed
        cursor = from
        record(Edit(insert = false, at = from, text = removed, before = to, after = from))
    }

    /** Moves by [move]; while a selection is active it grows with the cursor. Moving ends the typing run. */
    public fun moveCursor(move: CursorMove) {
        val next = move.next(lines, cursor) ?: return
        history.breakRun()
        cursor = text.clamp(next)
    }

    /** Takes the last edit back and puts the cursor where it was before it. */
    public fun undo(): Boolean = restore(history.undo(text))

    /** Applies the edit [undo] took back and puts the cursor where it was after it. */
    public fun redo(): Boolean = restore(history.redo(text))

    private fun restore(at: Pos?): Boolean {
        if (at == null) return false
        selectionStart = null
        cursor = text.clamp(at)
        return true
    }
}
