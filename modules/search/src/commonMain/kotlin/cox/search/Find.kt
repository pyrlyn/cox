package cox.search

/** A file found by name, with the time it can be ordered by. */
public data class Candidate(
    /** The path as shown to the caller. */
    public val display: String,
    /** Last modification in nanoseconds since the Unix epoch; 0 when it could not be read, so it sorts oldest. */
    public val modifiedNanos: Long,
)

/** Name-based lookup over the walk of [SearchWalk]. */
public class FileFinder(
    private val files: SearchFiles,
) {
    /**
     * Every file under [root] whose name or whole path [pattern] matches, in walk order. A pattern that does not
     * compile throws [SearchPatternException].
     */
    public suspend fun find(
        root: SearchRoot,
        pattern: String,
    ): List<Candidate> {
        val glob = compileGlob(pattern)
        return SearchWalk(files)
            .files(root)
            .filter { glob.matches(baseName(it)) || glob.matches(it) }
            .map { Candidate(it, files.modifiedNanos(it) ?: 0L) }
    }
}

/**
 * [found] reordered by the fuzzy score of [query] against each path, best first, without the paths it does not
 * match. Among equal scores the shorter path leads, then the earlier one in [found].
 */
public fun rankByQuery(
    found: List<Candidate>,
    query: String,
): List<Candidate> {
    val fuzzy = FuzzyQuery(query, paths = true)
    return found
        .mapNotNull { candidate -> fuzzy.score(candidate.display)?.let { it.score to candidate } }
        .sortedWith(compareByDescending<Pair<Int, Candidate>> { it.first }.thenBy { it.second.display.length })
        .map { it.second }
}
