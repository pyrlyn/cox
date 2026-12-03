package cox.search

/** How a query scored one text: the score, higher is better, and the matched character offsets, ascending, once. */
public data class FuzzyMatch(
    /** The sum of every atom's score. */
    public val score: Int,
    /** Offsets of the matched characters; a character is a grapheme cluster, as a picker draws it. */
    public val indices: List<Int>,
)

/** How one atom of a query must match. */
internal enum class AtomKind {
    FUZZY,
    SUBSTRING,
    PREFIX,
    POSTFIX,
    EXACT,
}

/** One space-separated word of a query. */
internal class Atom(
    val needle: String,
    val kind: AtomKind,
    val inverse: Boolean,
) {
    /** Smart case: a needle with no upper-case letter matches either case. */
    val ignoreCase: Boolean = needle.none { it.isUpperCase() }

    companion object {
        /**
         * The `fzf` syntax `nucleo` reads: `!` negates, `^` anchors at the start, `'` asks for a substring, a
         * trailing `$` anchors at the end, and a `\` before one of those makes it literal.
         */
        fun parse(raw: String): Atom {
            val inverse = raw.startsWith('!')
            var text = if (inverse) raw.drop(1) else raw
            var kind =
                when {
                    text.startsWith('^') -> AtomKind.PREFIX
                    text.startsWith('\'') -> AtomKind.SUBSTRING
                    else -> AtomKind.FUZZY
                }
            // Drop the mark, or the backslash that made it literal.
            if (kind != AtomKind.FUZZY || text.startsWith("\\^") || text.startsWith("\\'")) text = text.drop(1)
            var dollar = ""
            if (text.endsWith("\\$")) {
                dollar = "$"
                text = text.removeSuffix("\\$")
            } else if (text.endsWith('$')) {
                kind = if (kind == AtomKind.FUZZY) AtomKind.POSTFIX else AtomKind.EXACT
                text = text.dropLast(1)
            }
            if (inverse && kind == AtomKind.FUZZY) kind = AtomKind.SUBSTRING
            return Atom(text.replace("\\ ", " ") + dollar, kind, inverse)
        }
    }
}

/**
 * One query scored against many short texts: what a picker needs to rank and to draw the matched characters bold.
 * The query is split at unescaped spaces into atoms; every atom must match (an inverse atom must not) and their
 * scores add up. Unlike `nucleo`, letters with diacritics are not folded to their base letter.
 *
 * With [paths], `/` is the delimiter and the start of the text counts as just after one; otherwise `/,:;|` are
 * delimiters and the start counts as just after a space. [FuzzyScorer] says how one atom is scored.
 */
public class FuzzyQuery(
    query: String,
    private val paths: Boolean,
) {
    private val atoms: List<Atom> = splitAtoms(query).map(Atom::parse).filter { it.needle.isNotEmpty() }

    /** [text]'s score and matched characters, or null when the query does not match it. */
    public fun score(text: String): FuzzyMatch? {
        val scorer = FuzzyScorer(text, paths)
        var total = 0
        val indices = mutableSetOf<Int>()
        for (atom in atoms) {
            val found = scorer.match(atom)
            if ((found == null) != atom.inverse) return null
            if (found != null) {
                total += found.score
                indices += found.indices
            }
        }
        return FuzzyMatch(total, indices.sorted())
    }
}

private fun splitAtoms(query: String): List<String> {
    val atoms = mutableListOf<String>()
    val current = StringBuilder()
    for (char in query) {
        if (char == ' ' && !current.endsWith('\\')) {
            atoms += current.toString()
            current.clear()
        } else {
            current.append(char)
        }
    }
    atoms += current.toString()
    return atoms
}
