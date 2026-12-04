package cox.tui

private const val TAB_WIDTH = 4

private typealias KeyEdit = TextArea.(shift: Boolean) -> Unit

private data class Chord(
    val code: KeyCode,
    val ctrl: Boolean,
    val alt: Boolean,
)

private fun move(m: CursorMove): KeyEdit = { shift -> moveWithShift(m, shift) }

private fun edit(action: TextArea.() -> Unit): KeyEdit = { _ -> action() }

private fun ch(c: String) = KeyCode.Char(c)

/** The emacs-style keys of the archive's text area; scrolling keys are the view's, so they edit nothing here. */
private val chords: Map<Chord, KeyEdit> =
    buildMap {
        fun bind(
            code: KeyCode,
            ctrl: Boolean,
            alt: Boolean,
            action: KeyEdit,
        ) = put(Chord(code, ctrl, alt), action)
        bind(ch("m"), ctrl = true, alt = false, edit { insertNewline() })
        bind(KeyCode.Named.Tab, ctrl = false, alt = false, edit { insertTab() })
        bind(ch("h"), ctrl = true, alt = false, edit { deleteChar() })
        bind(KeyCode.Named.Backspace, ctrl = false, alt = false, edit { deleteChar() })
        bind(ch("d"), ctrl = true, alt = false, edit { deleteNextChar() })
        bind(KeyCode.Named.Delete, ctrl = false, alt = false, edit { deleteNextChar() })
        bind(ch("k"), ctrl = true, alt = false, edit { deleteLineByEnd() })
        bind(ch("j"), ctrl = true, alt = false, edit { deleteLineByHead() })
        bind(ch("w"), ctrl = true, alt = false, edit { deleteWord() })
        bind(ch("h"), ctrl = false, alt = true, edit { deleteWord() })
        bind(KeyCode.Named.Backspace, ctrl = false, alt = true, edit { deleteWord() })
        bind(ch("d"), ctrl = false, alt = true, edit { deleteNextWord() })
        bind(KeyCode.Named.Delete, ctrl = false, alt = true, edit { deleteNextWord() })
        val plain =
            mapOf(
                ch("n") to CursorMove.Down,
                ch("p") to CursorMove.Up,
                ch("f") to CursorMove.Forward,
                ch("b") to CursorMove.Back,
                ch("a") to CursorMove.Head,
                ch("e") to CursorMove.End,
            )
        plain.forEach { (c, m) -> bind(c, ctrl = true, alt = false, move(m)) }
        val arrows =
            mapOf(
                KeyCode.Named.Down to CursorMove.Down,
                KeyCode.Named.Up to CursorMove.Up,
                KeyCode.Named.Right to CursorMove.Forward,
                KeyCode.Named.Left to CursorMove.Back,
            )
        arrows.forEach { (c, m) -> bind(c, ctrl = false, alt = false, move(m)) }
        val both =
            mapOf(
                KeyCode.Named.Left to CursorMove.Head,
                ch("b") to CursorMove.Head,
                KeyCode.Named.Right to CursorMove.End,
                ch("f") to CursorMove.End,
                KeyCode.Named.Up to CursorMove.Top,
                ch("p") to CursorMove.Top,
                KeyCode.Named.Down to CursorMove.Bottom,
                ch("n") to CursorMove.Bottom,
            )
        both.forEach { (c, m) -> bind(c, ctrl = true, alt = true, move(m)) }
        val alt =
            mapOf(
                ch("<") to CursorMove.Top,
                ch(">") to CursorMove.Bottom,
                ch("f") to CursorMove.WordForward,
                ch("b") to CursorMove.WordBack,
                ch("]") to CursorMove.ParagraphForward,
                ch("n") to CursorMove.ParagraphForward,
                ch("[") to CursorMove.ParagraphBack,
                ch("p") to CursorMove.ParagraphBack,
            )
        alt.forEach { (c, m) -> bind(c, ctrl = false, alt = true, move(m)) }
        val ctrl =
            mapOf(
                KeyCode.Named.Right to CursorMove.WordForward,
                KeyCode.Named.Left to CursorMove.WordBack,
                KeyCode.Named.Down to CursorMove.ParagraphForward,
                KeyCode.Named.Up to CursorMove.ParagraphBack,
            )
        ctrl.forEach { (c, m) -> bind(c, ctrl = true, alt = false, move(m)) }
        bind(ch("u"), ctrl = true, alt = false, edit { undo() })
        bind(ch("r"), ctrl = true, alt = false, edit { redo() })
        bind(ch("y"), ctrl = true, alt = false, edit { paste() })
        bind(ch("x"), ctrl = true, alt = false, edit { cut() })
        bind(ch("c"), ctrl = true, alt = false, edit { copy() })
    }

/** Keys that mean the same whatever ctrl and alt say. */
private val anyModifier: Map<KeyCode, KeyEdit> =
    mapOf(
        KeyCode.Named.Enter to edit { insertNewline() },
        KeyCode.Named.Home to move(CursorMove.Head),
        KeyCode.Named.End to move(CursorMove.End),
    )

/** Edits the text for [key] the way the archive's text area did. */
public fun TextArea.input(key: Key) {
    val chord = Chord(key.code, key.ctrl, key.alt)
    val action =
        chords[chord] ?: anyModifier[key.code]
            ?: key.char?.takeIf { !key.ctrl && !key.alt }?.let { c -> edit { insertChar(c) } }
    action?.invoke(this, key.shift)
}

/** A move from the keyboard: Shift grows a selection from where the cursor was, any other move ends it. */
internal fun TextArea.moveWithShift(
    move: CursorMove,
    shift: Boolean,
) {
    if (move.next(lines, cursor) == null) return
    if (!shift) {
        cancelSelection()
    } else if (!isSelecting) {
        startSelection()
    }
    moveCursor(move)
}

/** Spaces up to the next tab stop. */
internal fun TextArea.insertTab(): Boolean {
    deleteSelection(yank = false)
    return insertStr(" ".repeat(TAB_WIDTH - cursor.col % TAB_WIDTH))
}
