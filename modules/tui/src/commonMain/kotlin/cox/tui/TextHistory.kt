package cox.tui

// A pause longer than this ends the current typing run, as in most editors.
private const val GROUP_INTERVAL_MS = 500L

// The archive's text area kept this many undo steps.
private const val MAX_EDITS = 50

/**
 * One undoable change: [text] (lines without their newlines) inserted or removed at [at]. [before] and [after] are
 * the cursor on either side; undo puts the cursor back on [before], redo on [after]. [single] marks a typed or
 * backspaced character, the only edit a typing run grows by.
 */
internal class Edit(
    val insert: Boolean,
    var at: Pos,
    var text: List<String>,
    val before: Pos,
    var after: Pos,
    val single: Boolean = false,
) {
    fun redo(lines: TextLines): Pos {
        if (insert) lines.insert(at, text) else lines.remove(at, lines.end(at, text))
        return after
    }

    fun undo(lines: TextLines): Pos {
        if (insert) lines.remove(at, lines.end(at, text)) else lines.insert(at, text)
        return before
    }

    /**
     * Grows this run by [next] when it starts where this one ended. A run covers one [CharKind], so undo stops on
     * the same boundaries as a word motion; whitespace joins the run it ends instead of starting a new one.
     */
    fun merge(next: Edit): Boolean {
        val joins = after == next.before && next.single && insert == next.insert && text.size == 1
        val char = next.text.first()
        if (!joins || !continuesRun(char)) return false
        // Backspace walks the line backwards, so a deleting run grows from the front.
        text = listOf(if (insert) text.first() + char else char + text.first())
        if (!insert) at = next.at
        after = next.after
        return true
    }

    private fun continuesRun(next: String): Boolean {
        val chars = TextLines.codePoints(text.first())
        val edge = if (insert) chars.lastOrNull() else chars.firstOrNull()
        return CharKind.of(next) == CharKind.Space || (edge != null && CharKind.of(edge) == CharKind.of(next))
    }
}

/** The undo stack of a [TextArea]. */
internal class TextHistory(
    private val clock: () -> Long,
) {
    private val edits = ArrayList<Edit>()
    private var index = 0
    private var runOpen = false
    private var lastEditAt: Long? = null

    /** Records [edit]; with [coalesce] a typed character joins the open run instead of being its own step. */
    fun push(
        edit: Edit,
        coalesce: Boolean,
    ) {
        val now = clock()
        val extends = runOpen && index == edits.size && lastEditAt?.let { now - it < GROUP_INTERVAL_MS } == true
        if (!(coalesce && extends && edits.lastOrNull()?.merge(edit) == true)) {
            if (edits.size == MAX_EDITS) {
                edits.removeAt(0)
                index = (index - 1).coerceAtLeast(0)
            }
            edits.subList(index, edits.size).clear()
            edits += edit
            index = edits.size
        }
        runOpen = edit.single
        lastEditAt = now
    }

    /** Ends the current typing run: the next character starts a new undo step. */
    fun breakRun() {
        runOpen = false
    }

    fun undo(lines: TextLines): Pos? {
        if (index == 0) return null
        index--
        runOpen = false
        return edits[index].undo(lines)
    }

    fun redo(lines: TextLines): Pos? {
        if (index == edits.size) return null
        runOpen = false
        return edits[index++].redo(lines)
    }
}
