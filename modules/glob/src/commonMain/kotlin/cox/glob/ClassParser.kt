package cox.glob

/**
 * Reads a character class after its `[`. A `]` or `-` right after the opening (and its `!` or `^`) is literal, a
 * `-` between two characters makes a range, and a `-` at the end is literal.
 */
internal class ClassParser(
    private val cursor: Cursor,
) {
    private val ranges = mutableListOf<Pair<String, String>>()
    private var inRange = false

    fun parse(): Token.Class {
        val negated = cursor.peek() in NEGATIONS
        if (negated) cursor.bump()
        var first = true
        while (true) {
            val char = cursor.bump() ?: cursor.fail(UNCLOSED_CLASS)
            if (char == "]" && !first) break
            take(char, first)
            first = false
        }
        if (inRange) ranges += "-" to "-"
        return Token.Class(negated, ranges.toList())
    }

    private fun take(
        char: String,
        first: Boolean,
    ) {
        when {
            first && (char == "]" || char == "-") -> ranges += char to char
            char == "-" && !inRange -> inRange = true
            else -> add(char)
        }
    }

    private fun add(char: String) {
        if (inRange) {
            val start = ranges.last().first
            if (Utf8Order.compare(char, start) < 0) cursor.fail("invalid range; '$start' > '$char'")
            ranges[ranges.lastIndex] = start to char
        } else {
            ranges += char to char
        }
        inRange = false
    }

    private companion object {
        const val UNCLOSED_CLASS = "unclosed character class; missing ']'"
        val NEGATIONS = setOf("!", "^")
    }
}
