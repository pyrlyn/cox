package cox.tools

import cox.protocol.denied
import cox.syntax.Def
import cox.syntax.Outlines
import cox.syntax.findSymbol

/** How many definitions a missed symbol is answered with. */
private const val CLOSEST_DEFINITIONS = 3

/**
 * The `a-b` line range of the one definition [symbol] names in [content]. No match or several are `Denied` with the
 * candidates, so the model's next call can be exact instead of a guess.
 */
internal fun symbolRange(
    outlines: Outlines,
    path: String,
    content: String,
    symbol: String,
): String {
    val defs =
        outlines.definitions(path, content)
            ?: throw denied("`symbol` needs a .rs, .ts, .tsx, .py or .go file; use `lines` or `mode: \"outline\"`")
    val hits = findSymbol(defs, symbol)
    if (hits.size == 1) return "${hits[0].start}-${hits[0].end}"
    throw denied(
        if (hits.isEmpty()) {
            "symbol `$symbol` not found. Closest:\n${closest(defs, symbol)}"
        } else {
            "symbol `$symbol` matches ${hits.size} definitions; qualify it or use `lines`:\n" +
                hits.joinToString("\n") { it.span() }
        },
    )
}

private fun Def.span(): String = "$start-$end: $name"

/** The definitions whose names are most like [symbol], by the same measure `edit` ranks a missed `old` with. */
private fun closest(
    defs: List<Def>,
    symbol: String,
): String {
    val wanted = symbol.trim().lowercase()
    val named = defs.filter { it.name.isNotEmpty() }
    if (named.isEmpty()) return "(no named definitions in this file)"
    return named
        .sortedByDescending { similarity(wanted, it.name.lowercase()) }
        .take(CLOSEST_DEFINITIONS)
        .joinToString("\n") { it.span() }
}
