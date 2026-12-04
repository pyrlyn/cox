package cox.tui

/** A cursor motion of a [TextArea]. [next] is where it lands, or `null` when it cannot move. */
public sealed interface CursorMove {
    /** Where the motion takes the cursor at [at] in [lines]. */
    public fun next(
        lines: List<String>,
        at: Pos,
    ): Pos?

    /** Right, onto the next line at the end of one. */
    public data object Forward : CursorMove {
        override fun next(
            lines: List<String>,
            at: Pos,
        ): Pos? =
            when {
                at.col < width(lines, at.row) -> Pos(at.row, at.col + 1)
                at.row + 1 < lines.size -> Pos(at.row + 1, 0)
                else -> null
            }
    }

    /** Left, onto the end of the previous line at the start of one. */
    public data object Back : CursorMove {
        override fun next(
            lines: List<String>,
            at: Pos,
        ): Pos? =
            when {
                at.col > 0 -> Pos(at.row, at.col - 1)
                at.row > 0 -> Pos(at.row - 1, width(lines, at.row - 1))
                else -> null
            }
    }

    /** Up a line, the column kept where the line is long enough. */
    public data object Up : CursorMove {
        override fun next(
            lines: List<String>,
            at: Pos,
        ): Pos? = (at.row - 1).takeIf { it >= 0 }?.let { Pos(it, minOf(at.col, width(lines, it))) }
    }

    /** Down a line, the column kept where the line is long enough. */
    public data object Down : CursorMove {
        override fun next(
            lines: List<String>,
            at: Pos,
        ): Pos? = (at.row + 1).takeIf { it < lines.size }?.let { Pos(it, minOf(at.col, width(lines, it))) }
    }

    /** The start of the line. */
    public data object Head : CursorMove {
        override fun next(
            lines: List<String>,
            at: Pos,
        ): Pos = Pos(at.row, 0)
    }

    /** The end of the line. */
    public data object End : CursorMove {
        override fun next(
            lines: List<String>,
            at: Pos,
        ): Pos = Pos(at.row, width(lines, at.row))
    }

    /** The first line, the column kept where it is long enough. */
    public data object Top : CursorMove {
        override fun next(
            lines: List<String>,
            at: Pos,
        ): Pos = Pos(0, minOf(at.col, width(lines, 0)))
    }

    /** The last line, the column kept where it is long enough. */
    public data object Bottom : CursorMove {
        override fun next(
            lines: List<String>,
            at: Pos,
        ): Pos = Pos(lines.lastIndex, minOf(at.col, width(lines, lines.lastIndex)))
    }

    /** [row] and [col], each clamped into the text. */
    public data class Jump(
        val row: Int,
        val col: Int,
    ) : CursorMove {
        override fun next(
            lines: List<String>,
            at: Pos,
        ): Pos {
            val r = row.coerceIn(0, lines.lastIndex)
            return Pos(r, col.coerceIn(0, width(lines, r)))
        }
    }

    /** The start of the next word, else the start of the next line, else the end of this one. */
    public data object WordForward : CursorMove {
        override fun next(
            lines: List<String>,
            at: Pos,
        ): Pos =
            Words.startForward(chars(lines, at.row), at.col)?.let { Pos(at.row, it) }
                ?: if (at.row + 1 < lines.size) Pos(at.row + 1, 0) else Pos(at.row, width(lines, at.row))
    }

    /** The start of this or the previous word, else the end of the previous line, else the start of this one. */
    public data object WordBack : CursorMove {
        override fun next(
            lines: List<String>,
            at: Pos,
        ): Pos =
            Words.startBackward(chars(lines, at.row), at.col)?.let { Pos(at.row, it) }
                ?: if (at.row > 0) Pos(at.row - 1, width(lines, at.row - 1)) else Pos(at.row, 0)
    }

    /** The last character of the next word end after the cursor, on this line or a later one. */
    public data object WordEnd : CursorMove {
        override fun next(
            lines: List<String>,
            at: Pos,
        ): Pos {
            // The cursor's own column is never the answer, so the search starts one past it.
            val here = Words.inclusiveEndForward(chars(lines, at.row), at.col + 1)?.let { Pos(at.row, it) }
            val later =
                (at.row + 1 until lines.size).firstNotNullOfOrNull { row ->
                    Words.inclusiveEndForward(chars(lines, row), 0)?.let { Pos(row, it) }
                }
            return here ?: later ?: Pos(lines.lastIndex, width(lines, lines.lastIndex))
        }
    }

    /** The first line of the next paragraph. */
    public data object ParagraphForward : CursorMove {
        override fun next(
            lines: List<String>,
            at: Pos,
        ): Pos {
            val row =
                (at.row + 1 until lines.size).firstOrNull { lines[it].isNotEmpty() && lines[it - 1].isEmpty() }
                    ?: lines.lastIndex
            return Pos(row, minOf(at.col, width(lines, row)))
        }
    }

    /** The first line of this or the previous paragraph. */
    public data object ParagraphBack : CursorMove {
        override fun next(
            lines: List<String>,
            at: Pos,
        ): Pos? {
            if (at.row == 0) return null
            val target = (at.row - 1 downTo 1).firstOrNull { lines[it - 1].isEmpty() && lines[it].isNotEmpty() } ?: 0
            return Pos(target, minOf(at.col, width(lines, target)))
        }
    }

    public companion object {
        internal fun chars(
            lines: List<String>,
            row: Int,
        ): List<String> = TextLines.codePoints(lines[row])

        internal fun width(
            lines: List<String>,
            row: Int,
        ): Int = TextLines.columnCount(lines[row])
    }
}
