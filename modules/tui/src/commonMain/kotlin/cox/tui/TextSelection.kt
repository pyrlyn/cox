package cox.tui

/** Whether a selection is active. */
public val TextArea.isSelecting: Boolean get() = selectionStart != null

/** The yank buffer as text: what `copy` and `cut` took, and what `paste` inserts. */
public var TextArea.yankText: String
    get() = yank.joinToString("\n")
    set(value) {
        yank = value.split('\n')
    }

/** Starts a selection at the cursor; moving the cursor grows it. */
public fun TextArea.startSelection() {
    selectionStart = cursor
}

public fun TextArea.cancelSelection() {
    selectionStart = null
}

/** The selected span in order, or `null` when nothing (or nothing but the cursor) is selected. */
internal fun TextArea.selection(): Pair<Pos, Pos>? {
    val start = selectionStart ?: return null
    return when {
        start < cursor -> start to cursor
        start > cursor -> cursor to start
        else -> null
    }
}

/** Yanks the selection and ends it. */
public fun TextArea.copy() {
    val span = selection()
    cancelSelection()
    if (span != null) yank = slice(span)
}

private fun TextArea.slice(span: Pair<Pos, Pos>): List<String> {
    val (from, to) = span
    val rows = lines
    val start = TextLines.offsetOf(rows[from.row], from.col)
    val end = TextLines.offsetOf(rows[to.row], to.col)
    return if (from.row == to.row) {
        listOf(rows[from.row].substring(start, end))
    } else {
        listOf(rows[from.row].substring(start)) + rows.subList(from.row + 1, to.row) + rows[to.row].substring(0, end)
    }
}

/** Yanks and removes the selection. */
public fun TextArea.cut(): Boolean = deleteSelection(yank = true)

/** Inserts the yank buffer at the cursor, over the selection if there is one. */
public fun TextArea.paste(): Boolean {
    deleteSelection(yank = false)
    return insertStr(yankText)
}

/** Removes the selection, if any, and ends it; with [yank] the text is yanked. */
internal fun TextArea.deleteSelection(yank: Boolean): Boolean {
    val span = selection()
    cancelSelection()
    span?.let { (from, to) -> deleteRange(from, to, yank) }
    return span != null
}
