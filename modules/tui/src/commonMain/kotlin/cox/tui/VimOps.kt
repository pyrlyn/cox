package cox.tui

/** How an operator treats the span a motion covered: whole lines, and whether the last character is in it. */
internal data class MotionShape(
    val linewise: Boolean,
    val inclusive: Boolean,
)

/** The text edits behind [Vim]'s keys. */
internal object VimOps {
    private const val MOTIONS = "hljkwbe0^\$G"

    // The motions a count simply repeats.
    private val repeatedMoves: Map<Char, CursorMove> =
        mapOf(
            'j' to CursorMove.Down,
            'k' to CursorMove.Up,
            'w' to CursorMove.WordForward,
            'b' to CursorMove.WordBack,
            'e' to CursorMove.WordEnd,
        )

    fun lineLength(
        area: TextArea,
        row: Int,
    ): Int = area.text.length(row)

    fun firstNonBlank(
        area: TextArea,
        row: Int,
    ): Int = area.lines.getOrNull(row)?.let { line -> TextLines.codePoints(line).takeWhile { it.isBlank() }.size } ?: 0

    fun ordered(
        a: Pos,
        b: Pos,
    ): Pair<Pos, Pos> = if (a <= b) a to b else b to a

    /** Moves to [pos]; a selection, if one is active, grows with it. */
    fun jump(
        area: TextArea,
        pos: Pos,
    ) = area.moveCursor(CursorMove.Jump(pos.row, pos.col))

    private fun select(
        area: TextArea,
        from: Pos,
        to: Pos,
    ) {
        area.cancelSelection()
        jump(area, from)
        area.startSelection()
        jump(area, to)
    }

    /** Moves the cursor by motion [c]; `null` when [c] is not a motion. */
    fun move(
        c: Char,
        count: Int?,
        area: TextArea,
    ): MotionShape? {
        if (c !in MOTIONS) return null
        val n = count ?: 1
        val (row, col) = area.cursor
        val step = repeatedMoves[c]
        when {
            step != null -> {
                repeat(n) { area.moveCursor(step) }
            }

            c == 'h' -> {
                jump(area, Pos(row, (col - n).coerceAtLeast(0)))
            }

            c == 'l' -> {
                jump(area, Pos(row, minOf(col + n, lineLength(area, row))))
            }

            c == '0' -> {
                area.moveCursor(CursorMove.Head)
            }

            c == '^' -> {
                jump(area, Pos(row, firstNonBlank(area, row)))
            }

            c == '$' -> {
                repeat(n - 1) { area.moveCursor(CursorMove.Down) }
                area.moveCursor(CursorMove.End)
            }

            // `gg` arrives here as `G` with a count of 1.
            else -> {
                val last = area.lines.lastIndex
                val to = count?.let { (it - 1).coerceIn(0, last) } ?: last
                jump(area, Pos(to, firstNonBlank(area, to)))
            }
        }
        return MotionShape(linewise = c in "jkG", inclusive = c in "e$")
    }

    /** `d`, `c` or `y` over [from] to [to] within lines. One cut per operator, so one `u` undoes it. */
    fun charwise(
        area: TextArea,
        op: Char,
        from: Pos,
        to: Pos,
    ) {
        select(area, from, to)
        if (op != 'y') {
            area.cut()
            return
        }
        area.copy()
        area.cancelSelection()
        jump(area, from)
    }

    /** `d`, `c` or `y` over the whole rows from [from] to [to]; the yank remembers it took lines. */
    fun linewise(
        area: TextArea,
        op: Char,
        from: Pos,
        to: Pos,
    ) {
        val last = area.lines.lastIndex
        val r0 = from.row
        val r1 = minOf(to.row, last)
        val yanked = area.lines.subList(r0, r1 + 1).joinToString("\n")
        val end = Pos(r1, lineLength(area, r1))
        when (op) {
            'y' -> {
                jump(area, Pos(r0, from.col))
            }

            'c' -> {
                select(area, Pos(r0, 0), end)
                area.cut()
            }

            else -> {
                // The line break after the rows goes too, or the one before them when they end the text.
                when {
                    r1 < last -> select(area, Pos(r0, 0), Pos(r1 + 1, 0))
                    r0 > 0 -> select(area, Pos(r0 - 1, lineLength(area, r0 - 1)), end)
                    else -> select(area, Pos(0, 0), end)
                }
                area.cut()
                val row = minOf(r0, area.lines.lastIndex)
                jump(area, Pos(row, firstNonBlank(area, row)))
            }
        }
        area.yankText = yanked
    }

    /** `p` and `P`: whole lines below or above after a linewise yank, otherwise the text after or at the cursor. */
    fun put(
        area: TextArea,
        before: Boolean,
        n: Int,
        linewise: Boolean,
    ) {
        val text = area.yankText
        val (row, col) = area.cursor
        when {
            linewise && before -> {
                area.moveCursor(CursorMove.Head)
                area.insertStr(List(n) { text }.joinToString("\n") + "\n")
                jump(area, Pos(row, 0))
            }

            linewise -> {
                area.moveCursor(CursorMove.End)
                area.insertStr("\n" + List(n) { text }.joinToString("\n"))
                jump(area, Pos(row + 1, 0))
            }

            else -> {
                if (!before && col < lineLength(area, row)) area.moveCursor(CursorMove.Forward)
                area.insertStr(text.repeat(n))
            }
        }
    }
}
