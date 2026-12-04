package cox.tui

// A code point outside the BMP takes two UTF-16 chars.
private const val SURROGATE_PAIR = 2

/** A place in the text: a row and a column counted in code points. */
public data class Pos(
    public val row: Int,
    public val col: Int,
) : Comparable<Pos> {
    override fun compareTo(other: Pos): Int = compareValuesBy(this, other, Pos::row, Pos::col)
}

/**
 * The lines of a [TextArea]. Columns count code points, as the archive's text area counted Rust chars, so an emoji
 * outside the BMP is one column and the cursor never lands inside a surrogate pair.
 */
internal class TextLines {
    val rows: MutableList<String> = mutableListOf("")

    fun length(row: Int): Int = rows.getOrNull(row)?.let(::columnCount) ?: 0

    /** Inserts [chunk] (lines without their newlines) at [at] and returns where the inserted text ends. */
    fun insert(
        at: Pos,
        chunk: List<String>,
    ): Pos {
        val line = rows[at.row]
        val split = offsetOf(line, at.col)
        val tail = line.substring(split)
        rows[at.row] = line.substring(0, split) + chunk.first()
        if (chunk.size == 1) {
            rows[at.row] += tail
            return Pos(at.row, at.col + columnCount(chunk.first()))
        }
        rows.addAll(at.row + 1, chunk.subList(1, chunk.lastIndex) + (chunk.last() + tail))
        return Pos(at.row + chunk.lastIndex, columnCount(chunk.last()))
    }

    /** Removes the text from [from] to [to] (`from <= to`) and returns it as lines without their newlines. */
    fun remove(
        from: Pos,
        to: Pos,
    ): List<String> {
        val first = rows[from.row]
        val last = rows[to.row]
        val start = offsetOf(first, from.col)
        val end = offsetOf(last, to.col)
        val removed =
            if (from.row == to.row) {
                listOf(first.substring(start, end))
            } else {
                listOf(first.substring(start)) + rows.subList(from.row + 1, to.row) + last.substring(0, end)
            }
        rows[from.row] = first.substring(0, start) + last.substring(end)
        rows.subList(from.row + 1, to.row + 1).clear()
        return removed
    }

    /** Where [chunk] inserted at [at] would end. */
    fun end(
        at: Pos,
        chunk: List<String>,
    ): Pos =
        if (chunk.size == 1) {
            Pos(at.row, at.col + columnCount(chunk.first()))
        } else {
            Pos(at.row + chunk.lastIndex, columnCount(chunk.last()))
        }

    /** [pos] moved into the text. */
    fun clamp(pos: Pos): Pos {
        val row = pos.row.coerceIn(0, rows.lastIndex)
        return Pos(row, pos.col.coerceIn(0, length(row)))
    }

    /** The code points of [row]. */
    fun chars(row: Int): List<String> = codePoints(rows[row])

    companion object {
        fun columnCount(s: String): Int = s.length - s.count { it.isLowSurrogate() }

        fun offsetOf(
            s: String,
            col: Int,
        ): Int {
            var offset = 0
            repeat(col) { if (offset < s.length) offset += if (s[offset].isHighSurrogate()) SURROGATE_PAIR else 1 }
            return offset.coerceAtMost(s.length)
        }

        fun codePoints(s: String): List<String> {
            val out = ArrayList<String>(s.length)
            var i = 0
            while (i < s.length) {
                val n = if (s[i].isHighSurrogate() && i + 1 < s.length) SURROGATE_PAIR else 1
                out += s.substring(i, i + n)
                i += n
            }
            return out
        }
    }
}
