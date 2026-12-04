package cox.syntax

import io.github.treesitter.ktreesitter.Parser
import io.github.treesitter.ktreesitter.Query
import io.github.treesitter.ktreesitter.QueryError

/**
 * [HighlightEngine] over tree-sitter and each grammar's own `highlights.scm`, compiled into this library. TypeScript
 * adds its queries to JavaScript's and TSX adds the JSX ones too, as the grammars' own manifests list them.
 */
public object TreeSitterHighlights : HighlightEngine {
    // Compiled on first use: a query takes longer to build than most blocks take to colour, and most sessions show
    // two or three languages at most. `lazy` locks, so two threads never build one twice.
    private val queries: Map<Grammar, Lazy<Query?>> = Grammar.entries.associateWith { lazy { compile(it) } }

    override fun highlight(
        grammar: Grammar,
        source: String,
    ): List<Highlight>? {
        val query = queries.getValue(grammar).value ?: return null
        return try {
            val tree = Parser(languageOf(grammar)).parse(source)
            val bytes = source.encodeToByteArray()
            val paint = arrayOfNulls<String>(bytes.size)
            val captures =
                query(tree.rootNode).captures().map { (index, match) ->
                    Capture(match.captures[index.toInt()], match.patternIndex.toInt())
                }
            // Wider nodes first and, on one node, later patterns first: what is painted last wins, so an inner node
            // and the earliest pattern decide a byte's colour, as tree-sitter's own highlighter decides it.
            for (capture in captures.sortedWith(PAINT_ORDER)) capture.paint(paint)
            runs(bytes, paint)
        } catch (_: IllegalStateException) {
            // The parser gave up: the block prints plain.
            null
        }
    }

    private fun compile(grammar: Grammar): Query? {
        val source = QUERY_FILES.getValue(grammar).joinToString("\n") { HighlightQueries.files.getValue(it) }
        return try {
            Query(languageOf(grammar), source)
        } catch (_: QueryError) {
            // A query this tree-sitter cannot read is a bad pin; the language prints plain rather than failing.
            null
        }
    }

    private val QUERY_FILES: Map<Grammar, List<String>> =
        mapOf(
            Grammar.BASH to listOf("bash/queries/highlights.scm"),
            Grammar.GO to listOf("go/queries/highlights.scm"),
            Grammar.PYTHON to listOf("python/queries/highlights.scm"),
            Grammar.RUST to listOf("rust/queries/highlights.scm"),
            Grammar.TYPESCRIPT to listOf(TYPESCRIPT, JAVASCRIPT),
            Grammar.TSX to listOf(TYPESCRIPT, "javascript/queries/highlights-jsx.scm", JAVASCRIPT),
            Grammar.DOCKERFILE to listOf("dockerfile/queries/highlights.scm"),
        )
}

private const val TYPESCRIPT = "typescript/queries/highlights.scm"
private const val JAVASCRIPT = "javascript/queries/highlights.scm"

private val PAINT_ORDER = compareByDescending<Capture> { it.end - it.start }.thenByDescending { it.pattern }

/** One capture: the bytes it covers, its name, and the pattern that made it. */
private class Capture(
    capture: io.github.treesitter.ktreesitter.QueryCapture,
    val pattern: Int,
) {
    val start = capture.node.startByte.toInt()
    val end = capture.node.endByte.toInt()

    // `_`-names are a query's own helpers, never a colour.
    private val name = capture.name.takeUnless { it.startsWith("_") }

    fun paint(paint: Array<String?>) {
        if (name != null) paint.fill(name, start, end.coerceAtMost(paint.size))
    }
}

/** [bytes] cut where the painted capture changes. */
private fun runs(
    bytes: ByteArray,
    paint: Array<String?>,
): List<Highlight> {
    val out = mutableListOf<Highlight>()
    var start = 0
    for (i in 1..bytes.size) {
        if (i == bytes.size || paint[i] != paint[start]) {
            out += Highlight(bytes.decodeToString(start, i), paint[start])
            start = i
        }
    }
    return out
}
