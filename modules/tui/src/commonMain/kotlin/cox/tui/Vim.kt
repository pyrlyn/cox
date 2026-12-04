package cox.tui

private const val DECIMAL = 10

/** `2d3w` deletes six words: the counts before and after an operator multiply; `null` when neither was typed. */
private fun combinedCount(
    typed: Int?,
    before: Int?,
): Int? = if (typed == null && before == null) null else (typed ?: 1) * (before ?: 1)

public enum class VimMode {
    Normal,
    Insert,
    Visual,
    VisualLine,
}

/**
 * Vim keys over the composer's text, on when `tui.vim` is set: motions `w b e 0 ^ $ gg G h j k l` with counts,
 * operators `d c y` over motions and text objects (`iw aw i" a" i' a' i( a( i[ a[ i{ a{`), `dd cc yy`, `p P x X`,
 * `u` and `Ctrl+R`, and the `v` and `V` visual modes. No `.` repeat, macros or registers. Enter and other control keys
 * fall through, so sending and interrupting still work.
 */
public class Vim {
    public var mode: VimMode = VimMode.Insert
        private set

    private var count: Int? = null

    // An operator waiting for its motion, with the count typed before it.
    private var op: Pair<Char, Int?>? = null

    // The first key of a two-key command: `g` of `gg`, `i` or `a` of a text object.
    private var prefix: Char? = null

    // Where `v` or `V` started.
    private var anchor = Pos(0, 0)

    // The yank came from whole lines, so `p` puts it on lines of its own.
    private var linewise = false

    private val visual: Boolean get() = mode == VimMode.Visual || mode == VimMode.VisualLine

    /** Runs [key] in vim terms. `true`: it was taken here; `false`: insert mode or a pass-through key. */
    public fun key(
        key: Key,
        area: TextArea,
    ): Boolean {
        // One insert session is one undo step, as in vim.
        if (!area.undoCoalescing) area.undoCoalescing = true
        val insert = mode == VimMode.Insert
        if (insert && key.code == KeyCode.Named.Esc) {
            mode = VimMode.Normal
            // Ends the insert run, so the next insert undoes on its own.
            area.undoCoalescing = true
        }
        return if (insert) key.code == KeyCode.Named.Esc else normalKey(key, area)
    }

    private fun normalKey(
        key: Key,
        area: TextArea,
    ): Boolean {
        val c = key.char?.singleOrNull()
        when {
            key.ctrl && key.char == "r" -> {
                repeat((count ?: 1).also { count = null }) { area.redo() }
            }

            key.ctrl || key.code == KeyCode.Named.Enter -> {
                return false
            }

            c != null -> {
                normal(c, area)
            }

            // Esc, or any other key, drops what was pending and leaves visual mode; it never reaches the turn.
            else -> {
                if (visual) {
                    area.cancelSelection()
                    mode = VimMode.Normal
                }
                count = null
                op = null
                prefix = null
            }
        }
        return true
    }

    /** A digit of a count or the first key of a two-key command, kept for the next key. */
    private fun pending(c: Char): Boolean {
        val digit = prefix == null && c.isDigit() && (c != '0' || count != null)
        val twoKey = prefix == null && (c == 'g' || ((op != null || visual) && (c == 'i' || c == 'a')))
        if (digit) count = (count ?: 0) * DECIMAL + c.digitToInt()
        if (twoKey) prefix = c
        return digit || twoKey
    }

    private fun normal(
        c: Char,
        area: TextArea,
    ) {
        if (pending(c)) return
        val (operator, before) = op ?: (null to null)
        op = null
        val counted = combinedCount(count, before)
        count = null
        val n = counted ?: 1
        val first = prefix
        prefix = null
        when {
            first == 'g' && c == 'g' -> {
                motion('G', n, operator, area)
            }

            first == 'i' || first == 'a' -> {
                textObject(first == 'i', c, operator, area)
            }

            // `g` before anything but a second `g` means nothing here.
            first != null -> {
                return
            }

            operator != null && c == operator -> {
                val row = area.cursor.row
                apply(operator, Pos(row, 0), Pos(row + n - 1, 0), true, area)
            }

            operator != null -> {
                motion(c, counted, operator, area)
            }

            else -> {
                command(c, counted, area)
            }
        }
    }

    private fun command(
        c: Char,
        counted: Int?,
        area: TextArea,
    ) {
        when {
            c in "dcyx" && visual -> visualOperator(c, area)
            c in "dcy" -> op = c to counted
            c == 'v' || c == 'V' -> toggleVisual(if (c == 'v') VimMode.Visual else VimMode.VisualLine, area)
            else -> simple[c]?.invoke(this, area, counted ?: 1) ?: motion(c, counted, null, area)
        }
    }

    private fun visualOperator(
        c: Char,
        area: TextArea,
    ) {
        val (a, b) = VimOps.ordered(anchor, area.cursor)
        val lines = mode == VimMode.VisualLine
        area.cancelSelection()
        mode = VimMode.Normal
        val end = Pos(b.row, minOf(b.col + 1, VimOps.lineLength(area, b.row)))
        apply(if (c == 'x') 'd' else c, a, end, lines, area)
    }

    private fun toggleVisual(
        want: VimMode,
        area: TextArea,
    ) {
        if (mode == want) {
            area.cancelSelection()
            mode = VimMode.Normal
            return
        }
        if (!visual) {
            anchor = area.cursor
            area.startSelection()
        }
        mode = want
    }

    /** Moves by motion [c]; with [operator], applies it over the span covered. */
    private fun motion(
        c: Char,
        counted: Int?,
        operator: Char?,
        area: TextArea,
    ) {
        val from = area.cursor
        val onWord =
            area.text
                .chars(from.row)
                .getOrNull(from.col)
                ?.isBlank() == false
        // `cw` on a word changes to its end, like `ce`.
        val m = if (c == 'w' && operator == 'c' && onWord) 'e' else c
        val shape = VimOps.move(m, counted, area)
        if (shape == null || operator == null) return
        var to = area.cursor
        // `dw` on a line's last word stops at the line's end.
        if (m == 'w' && to.row > from.row) to = Pos(from.row, VimOps.lineLength(area, from.row))
        if (shape.inclusive) to = Pos(to.row, minOf(to.col + 1, VimOps.lineLength(area, to.row)))
        apply(operator, from, to, shape.linewise, area)
    }

    private fun textObject(
        inner: Boolean,
        c: Char,
        operator: Char?,
        area: TextArea,
    ) {
        val (from, to) = VimObjects.span(area.lines, area.cursor, inner, c) ?: return
        if (operator != null) return apply(operator, from, to, false, area)
        anchor = from
        area.cancelSelection()
        VimOps.jump(area, from)
        area.startSelection()
        val row = (to.row - 1).coerceAtLeast(0)
        VimOps.jump(area, if (to.col > 0) Pos(to.row, to.col - 1) else Pos(row, VimOps.lineLength(area, row)))
    }

    /** `d`, `c` or `y` over [from] to [to]; whole rows when [lines]. */
    private fun apply(
        operator: Char,
        from: Pos,
        to: Pos,
        lines: Boolean,
        area: TextArea,
    ) {
        val (a, b) = VimOps.ordered(from, to)
        linewise = lines
        if (lines) VimOps.linewise(area, operator, a, b) else VimOps.charwise(area, operator, a, b)
        if (operator == 'c') mode = VimMode.Insert
    }

    private companion object {
        // The commands that need nothing but the count.
        val simple: Map<Char, Vim.(TextArea, Int) -> Unit> =
            mapOf(
                'i' to { _, _ -> mode = VimMode.Insert },
                'a' to { area, _ ->
                    if (area.cursor.col < VimOps.lineLength(area, area.cursor.row)) area.moveCursor(CursorMove.Forward)
                    mode = VimMode.Insert
                },
                'o' to { area, _ ->
                    area.moveCursor(CursorMove.End)
                    area.insertNewline()
                    mode = VimMode.Insert
                },
                'x' to { area, n ->
                    val (row, col) = area.cursor
                    apply('d', area.cursor, Pos(row, minOf(col + n, VimOps.lineLength(area, row))), false, area)
                },
                'X' to { area, n ->
                    val (row, col) = area.cursor
                    apply('d', Pos(row, (col - n).coerceAtLeast(0)), area.cursor, false, area)
                },
                'p' to { area, n -> VimOps.put(area, false, n, linewise) },
                'P' to { area, n -> VimOps.put(area, true, n, linewise) },
                'u' to { area, n -> repeat(n) { area.undo() } },
            )
    }
}
