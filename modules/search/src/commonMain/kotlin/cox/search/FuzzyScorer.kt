package cox.search

// The weights of `nucleo` (and `fzf` before it), so a query ranks texts the way the archive's picker did.
private const val SCORE_MATCH = 16
private const val PENALTY_GAP_START = 3
private const val PENALTY_GAP_EXTENSION = 1
private const val BONUS_BOUNDARY = SCORE_MATCH / 2
private const val BONUS_NON_WORD = BONUS_BOUNDARY
private const val BONUS_CAMEL = BONUS_BOUNDARY - PENALTY_GAP_EXTENSION
private const val BONUS_CONSECUTIVE = PENALTY_GAP_START + PENALTY_GAP_EXTENSION
private const val BONUS_FIRST_CHAR_MULTIPLIER = 2
private const val BONUS_BOUNDARY_WHITE = BONUS_BOUNDARY + 2
private const val BONUS_BOUNDARY_DELIMITER = BONUS_BOUNDARY + 1
private const val TEXT_DELIMITERS = "/,:;|"
private const val PATH_DELIMITERS = "/"

/** Below every reachable score, with room to subtract penalties without wrapping. */
private const val UNREACHABLE = Int.MIN_VALUE / 2

/** A gap opens after the match two columns back: the one just before is a run, not a gap. */
private const val GAP_FROM = 2

private enum class CharClass {
    WHITE,
    NON_WORD,
    DELIMITER,
    LOWER,
    UPPER,
    LETTER,
    NUMBER,
    ;

    val isWord: Boolean get() = this >= LOWER
}

/**
 * Scores one atom against one text, choosing the best alignment rather than the first one.
 *
 * Every matched character scores 16 plus the bonus of its position: 10 (8 for paths) after whitespace or at the start
 * of a plain text, 9 after a delimiter (also the start of a path), 8 after any other non-word character, 7 at a
 * lower-to-upper or letter-to-digit step, 8 on a non-word character itself. The first character of the atom counts
 * its bonus twice. A character right after the previous match gets at least 4, and at least the bonus of the word
 * start its run began at, so a contiguous run beats the same characters scattered over word starts; a gap between two
 * matches costs 3 plus 1 per further skipped character. Nothing is charged before the first match or after the last,
 * so the length of a text only breaks ties (see [rankByQuery]).
 */
internal class FuzzyScorer(
    text: String,
    paths: Boolean,
) {
    private val points = characters(text)
    private val folded = IntArray(points.size) { foldCase(points[it]) }
    private val bonus = bonuses(paths)

    fun match(atom: Atom): FuzzyMatch? {
        val raw = characters(atom.needle)
        val needle = if (atom.ignoreCase) IntArray(raw.size) { foldCase(raw[it]) } else raw
        val hay = if (atom.ignoreCase) folded else points
        return when {
            needle.isEmpty() || needle.size > hay.size -> null
            atom.kind == AtomKind.FUZZY -> Alignment(hay, needle).best()
            atom.kind == AtomKind.SUBSTRING -> bestSpan(hay, needle)
            atom.kind == AtomKind.PREFIX -> spanIf(hay, needle, 0)
            atom.kind == AtomKind.POSTFIX -> spanIf(hay, needle, hay.size - needle.size)
            hay.size == needle.size -> spanIf(hay, needle, 0)
            else -> null
        }
    }

    private fun bestSpan(
        hay: IntArray,
        needle: IntArray,
    ): FuzzyMatch? =
        (0..hay.size - needle.size)
            .filter { occursAt(hay, needle, it) }
            .map { span(it, needle.size) }
            .maxByOrNull { it.score }

    private fun spanIf(
        hay: IntArray,
        needle: IntArray,
        start: Int,
    ): FuzzyMatch? = if (occursAt(hay, needle, start)) span(start, needle.size) else null

    private fun occursAt(
        hay: IntArray,
        needle: IntArray,
        start: Int,
    ): Boolean = start >= 0 && start + needle.size <= hay.size && needle.indices.all { hay[start + it] == needle[it] }

    private fun span(
        start: Int,
        length: Int,
    ): FuzzyMatch {
        var total = SCORE_MATCH + bonus[start] * BONUS_FIRST_CHAR_MULTIPLIER
        var run = bonus[start]
        for (column in start + 1 until start + length) {
            total += SCORE_MATCH + followBonus(run, column)
            run = carried(run, column)
        }
        return FuzzyMatch(total, (start until start + length).toList())
    }

    /** The bonus of a character right after the previous match: a run keeps the bonus of the word it started at. */
    private fun followBonus(
        run: Int,
        column: Int,
    ): Int = maxOf(bonus[column], run, BONUS_CONSECUTIVE)

    /** The bonus a run carries on past [column]: a stronger word start inside the run replaces it. */
    private fun carried(
        run: Int,
        column: Int,
    ): Int = if (bonus[column] >= BONUS_BOUNDARY && bonus[column] > run) bonus[column] else run

    private fun bonuses(paths: Boolean): IntArray {
        val delimiters = if (paths) PATH_DELIMITERS else TEXT_DELIMITERS
        val white = if (paths) BONUS_BOUNDARY else BONUS_BOUNDARY_WHITE
        var previous = if (paths) CharClass.DELIMITER else CharClass.WHITE
        return IntArray(points.size) { index ->
            val current = classOf(points[index], delimiters)
            bonusFor(previous, current, white).also { previous = current }
        }
    }

    /** One row per needle character, one column per text character: the best score with that pair matched. */
    private inner class Alignment(
        private val hay: IntArray,
        private val needle: IntArray,
    ) {
        private val score = Array(needle.size) { IntArray(hay.size) { UNREACHABLE } }
        private val from = Array(needle.size) { IntArray(hay.size) { -1 } }

        // The bonus the run ending at a cell carries, so a word start lifts the characters that follow it.
        private val run = Array(needle.size) { IntArray(hay.size) }

        fun best(): FuzzyMatch? {
            for (column in hay.indices.filter { hay[it] == needle[0] }) {
                score[0][column] = SCORE_MATCH + bonus[column] * BONUS_FIRST_CHAR_MULTIPLIER
                run[0][column] = bonus[column]
            }
            for (row in 1 until needle.size) fill(row)
            val last = score.last()
            val end = last.indices.maxByOrNull { last[it] }?.takeIf { last[it] > UNREACHABLE } ?: return null
            return FuzzyMatch(last[end], trace(end))
        }

        private fun fill(row: Int) {
            val above = score[row - 1]
            var gap = UNREACHABLE
            var gapFrom = -1
            for (column in 1 until hay.size) {
                if (gap > UNREACHABLE) gap -= PENALTY_GAP_EXTENSION
                val opened = if (column >= GAP_FROM) above[column - GAP_FROM] - PENALTY_GAP_START else UNREACHABLE
                if (opened > UNREACHABLE && opened > gap) {
                    gap = opened
                    gapFrom = column - GAP_FROM
                }
                if (hay[column] == needle[row]) choose(row, column, gap, gapFrom)
            }
        }

        private fun choose(
            row: Int,
            column: Int,
            gap: Int,
            gapFrom: Int,
        ) {
            val adjacent = score[row - 1][column - 1]
            val before = run[row - 1][column - 1]
            val joined =
                if (adjacent > UNREACHABLE) adjacent + SCORE_MATCH + followBonus(before, column) else UNREACHABLE
            val skipped = if (gap > UNREACHABLE) gap + SCORE_MATCH + bonus[column] else UNREACHABLE
            if (joined >= skipped && joined > UNREACHABLE) {
                score[row][column] = joined
                from[row][column] = column - 1
                run[row][column] = carried(before, column)
            } else if (skipped > UNREACHABLE) {
                score[row][column] = skipped
                from[row][column] = gapFrom
                run[row][column] = bonus[column]
            }
        }

        private fun trace(end: Int): List<Int> {
            val columns = IntArray(needle.size)
            var column = end
            for (row in needle.indices.reversed()) {
                columns[row] = column
                column = from[row][column]
            }
            return columns.toList()
        }
    }
}

private fun classOf(
    point: Int,
    delimiters: String,
): CharClass {
    val char = bmpChar(point) ?: return CharClass.LETTER
    return when {
        char.isWhitespace() -> CharClass.WHITE
        char in delimiters -> CharClass.DELIMITER
        char.isLowerCase() -> CharClass.LOWER
        char.isUpperCase() -> CharClass.UPPER
        char.isDigit() -> CharClass.NUMBER
        char.isLetter() -> CharClass.LETTER
        else -> CharClass.NON_WORD
    }
}

private fun bonusFor(
    previous: CharClass,
    current: CharClass,
    white: Int,
): Int =
    when {
        current.isWord && previous == CharClass.WHITE -> white
        current.isWord && previous == CharClass.DELIMITER -> BONUS_BOUNDARY_DELIMITER
        current.isWord && previous == CharClass.NON_WORD -> BONUS_BOUNDARY
        previous == CharClass.LOWER && current == CharClass.UPPER -> BONUS_CAMEL
        previous != CharClass.NUMBER && current == CharClass.NUMBER -> BONUS_CAMEL
        current == CharClass.WHITE -> white
        current == CharClass.NON_WORD -> BONUS_NON_WORD
        else -> 0
    }
