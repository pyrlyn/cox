package cox.syntax

/** A stretch of source text and the highlight capture that names it (`keyword`, `string.escape`), or null for none. */
public data class Highlight(
    public val text: String,
    public val capture: String?,
)

/**
 * Splits source text into highlighted stretches. The real one runs tree-sitter highlight queries and exists on the
 * native targets only; what colours the stretches is given an engine, so it also runs where there is none.
 */
public fun interface HighlightEngine {
    /**
     * [source] read as [grammar], cut where the capture changes; the stretches joined give [source] back. Null when
     * the grammar has no highlight query or the parser gives up.
     */
    public fun highlight(
        grammar: Grammar,
        source: String,
    ): List<Highlight>?
}
