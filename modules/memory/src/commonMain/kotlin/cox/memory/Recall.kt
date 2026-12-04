package cox.memory

import kotlinx.io.files.Path

/** Cap for one search excerpt, in characters. */
internal const val EXCERPT_CHARS = 500

// How much text before the first hit an excerpt keeps, so the hit reads in its sentence.
private const val EXCERPT_LEAD = 200

/** One search hit: the fact's name and a capped excerpt of its body. */
public data class Hit(
    /** The fact's slug. */
    public val name: String,
    /** At most [EXCERPT_CHARS] characters, an ellipsis first when the start was cut. */
    public val excerpt: String,
)

/**
 * The facts in [dir] whose name and body contain every term of [query], case ignored, most term occurrences first
 * and then by name; the ones named in [seen] are skipped. This is the fallback when the store's index misses a
 * fact, such as one written by hand.
 */
public fun scanFacts(
    dir: Path,
    query: String,
    limit: Int,
    seen: Set<String> = emptySet(),
): List<Hit> {
    val terms = words(query).map { it.lowercase() }
    if (terms.isEmpty() || limit <= 0) return emptyList()
    return factPaths(dir)
        .mapNotNull { path ->
            val fact = readTextOrNull(path)?.let(::splitFact) ?: return@mapNotNull null
            val name = fact.name ?: path.name.removeSuffix(factFile(""))
            val hay = "$name\n${fact.body}".lowercase()
            if (name in seen || !terms.all { it in hay }) return@mapNotNull null
            // Occurrences that do not overlap, as the archive counted them.
            terms.sumOf { hay.split(it).size - 1 } to Hit(name, excerpt(fact.body, terms))
        }.sortedWith(compareByDescending<Pair<Int, Hit>> { it.first }.thenBy { it.second.name })
        .take(limit)
        .map { it.second }
}

/** A window of [body] around the first term it contains, capped at [EXCERPT_CHARS]. */
internal fun excerpt(
    body: String,
    terms: List<String>,
): String {
    val lower = body.lowercase()
    val at = terms.map { lower.indexOf(it) }.filter { it >= 0 }.minOrNull() ?: 0
    val start = maxOf(0, at - EXCERPT_LEAD)
    val window = body.drop(start).take(EXCERPT_CHARS)
    return if (start > 0) "…$window" else window
}
