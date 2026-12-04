package cox.tui

/**
 * Vim's text objects: the span of `iw`, `a"`, `i(` and the rest around the cursor, end exclusive. They are found in
 * the text flattened with its newlines, so `i(` and friends may span lines.
 */
internal object VimObjects {
    private const val QUOTE_PAIR = 2
    private val pairs = mapOf('(' to "()", ')' to "()", 'b' to "()", '[' to "[]", ']' to "[]", '{' to "{}", '}' to "{}")

    fun span(
        lines: List<String>,
        at: Pos,
        inner: Boolean,
        c: Char,
    ): Pair<Pos, Pos>? {
        val text = TextLines.codePoints(lines.joinToString("\n"))
        val flat = lines.take(at.row).sumOf { TextLines.columnCount(it) + 1 } + at.col
        val bracket = pairs[c] ?: "{}".takeIf { c == 'B' }
        val found =
            when {
                c == 'w' -> word(text, flat, inner)
                c == '"' || c == '\'' || c == '`' -> quote(text, flat, c.toString(), inner)
                bracket != null -> pair(text, flat, bracket[0].toString(), bracket[1].toString(), inner)
                else -> null
            }
        return found?.let { (s, e) -> unflatten(lines, s) to unflatten(lines, e) }
    }

    private fun unflatten(
        lines: List<String>,
        index: Int,
    ): Pos {
        var i = index
        for ((row, line) in lines.withIndex()) {
            val len = TextLines.columnCount(line)
            if (i <= len) return Pos(row, i)
            i -= len + 1
        }
        return Pos(lines.lastIndex, TextLines.columnCount(lines.last()))
    }

    /** Whitespace, word characters, punctuation: `iw` spans one class. */
    private enum class Kind { Blank, Word, Punct }

    private fun classOf(c: String): Kind =
        when {
            c.isBlank() -> Kind.Blank
            c == "_" || c.all { it.isLetterOrDigit() || it.isSurrogate() } -> Kind.Word
            else -> Kind.Punct
        }

    private fun same(
        t: List<String>,
        i: Int,
        k: Kind,
    ): Boolean = t.getOrNull(i)?.let { it != "\n" && classOf(it) == k } == true

    private fun word(
        t: List<String>,
        at: Int,
        inner: Boolean,
    ): Pair<Int, Int>? {
        val here = t.getOrNull(at)?.takeIf { it != "\n" } ?: return null
        val kind = classOf(here)
        var s = at
        var e = at
        while (s > 0 && same(t, s - 1, kind)) s--
        while (same(t, e, kind)) e++
        return if (inner) s to e else around(t, s to e, kind)
    }

    /**
     * `aw` takes the whitespace after the word, or before it when there is none; on whitespace it takes the word that
     * follows.
     */
    private fun around(
        t: List<String>,
        word: Pair<Int, Int>,
        kind: Kind,
    ): Pair<Int, Int> {
        var (s, e) = word
        val next = t.getOrNull(e)?.let(::classOf) ?: kind
        when {
            kind == Kind.Blank -> while (same(t, e, next)) e++
            same(t, e, Kind.Blank) -> while (same(t, e, Kind.Blank)) e++
            else -> while (s > 0 && same(t, s - 1, Kind.Blank)) s--
        }
        return s to e
    }

    /**
     * `i"` and `a"`: the quoted span on the cursor's line that holds or follows the cursor; quotes pair left to
     * right.
     */
    private fun quote(
        t: List<String>,
        at: Int,
        q: String,
        inner: Boolean,
    ): Pair<Int, Int>? {
        val from = at.coerceAtMost(t.size)
        val start = t.subList(0, from).lastIndexOf("\n") + 1
        val end = t.subList(from, t.size).indexOf("\n").let { if (it < 0) t.size else from + it }
        val quotes = (start until end).filter { t[it] == q }
        val (o, c) =
            quotes.chunked(QUOTE_PAIR).filter { it.size == QUOTE_PAIR }.firstOrNull { at <= it[1] }
                ?: return null
        return if (inner) o + 1 to c else o to c + 1
    }

    /** `i(` and `a(` and friends: the innermost balanced pair around the cursor. */
    private fun pair(
        t: List<String>,
        at: Int,
        open: String,
        close: String,
        inner: Boolean,
    ): Pair<Int, Int>? {
        val from = at.coerceAtMost(t.lastIndex)
        // On the closing bracket the cursor is inside its pair, so the search back starts before it.
        val start = if (t.getOrNull(from) == close) from - 1 else from
        val o = balanced(t, start downTo 0, open, close)
        val c = o?.let { balanced(t, it + 1 until t.size, close, open) }
        return when {
            o == null || c == null -> null
            inner -> o + 1 to c
            else -> o to c + 1
        }
    }

    /** The first of [indices] holding [want] outside any pair that [nested] opens on the way. */
    private fun balanced(
        t: List<String>,
        indices: IntProgression,
        want: String,
        nested: String,
    ): Int? {
        var depth = 0
        return indices.firstOrNull { i ->
            when {
                t[i] == nested -> depth++.let { false }
                t[i] == want && depth == 0 -> true
                t[i] == want -> depth--.let { false }
                else -> false
            }
        }
    }
}
