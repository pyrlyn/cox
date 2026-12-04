package cox.tui

/**
 * Word boundaries as the archive's text area (tui-textarea) drew them: whitespace, ASCII punctuation, and everything
 * else (`_` included) are three kinds, and a word is a run of one kind. Undo runs stop on the same boundaries.
 */
internal enum class CharKind {
    Space,
    Punct,
    Other,
    ;

    companion object {
        fun of(c: String): CharKind {
            val ch = c.singleOrNull()
            return when {
                c.isNotEmpty() && c.all { it.isWhitespace() } -> Space
                ch == '_' -> Other
                ch != null && ch.code < ASCII_LIMIT && !ch.isLetterOrDigit() && ch > ' ' -> Punct
                else -> Other
            }
        }

        private const val ASCII_LIMIT = 0x7f
    }
}

/** Column finders over the code points of one line. */
internal object Words {
    fun startForward(
        line: List<String>,
        from: Int,
    ): Int? {
        if (from >= line.size) return null
        var prev = CharKind.of(line[from])
        return (from + 1 until line.size).firstOrNull { col ->
            val cur = CharKind.of(line[col])
            (cur != CharKind.Space && prev != cur).also { prev = cur }
        }
    }

    fun exclusiveEndForward(
        line: List<String>,
        from: Int,
    ): Int? {
        if (from >= line.size) return null
        var prev = CharKind.of(line[from])
        return (from + 1 until line.size).firstOrNull { col ->
            val cur = CharKind.of(line[col])
            (prev != CharKind.Space && prev != cur).also { prev = cur }
        }
    }

    fun inclusiveEndForward(
        line: List<String>,
        from: Int,
    ): Int? {
        if (from >= line.size) return null
        var prev = CharKind.of(line[from])
        val end =
            (from + 1 until line.size).firstOrNull { col ->
                val cur = CharKind.of(line[col])
                (prev != CharKind.Space && cur != prev).also { prev = cur }
            }
        return end?.let { it - 1 } ?: (line.lastIndex.takeIf { prev != CharKind.Space })
    }

    fun startBackward(
        line: List<String>,
        from: Int,
    ): Int? {
        val before = line.subList(0, from.coerceAtMost(line.size)).asReversed()
        if (before.isEmpty()) return null
        var cur = CharKind.of(before.first())
        val found =
            (1 until before.size).firstOrNull { i ->
                val next = CharKind.of(before[i])
                (cur != CharKind.Space && next != cur).also { cur = next }
            }
        return found?.let { from - it } ?: 0.takeIf { cur != CharKind.Space }
    }
}
