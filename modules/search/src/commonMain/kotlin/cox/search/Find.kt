package cox.search

import cox.glob.Utf8Order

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

/**
 * [rows] reordered by the fuzzy score of [query], best first, without the rows it does not match; equal scores in
 * UTF-8 order, as the archive's picker sorted them, so a list ranks the same on every run. Rows are scored as paths,
 * the one config the picker shares with `glob`.
 */
public fun rankRows(
    rows: List<String>,
    query: String,
): List<String> {
    val fuzzy = FuzzyQuery(query, paths = true)
    return rows
        .mapNotNull { row -> fuzzy.score(row)?.let { it.score to row } }
        .sortedWith(compareByDescending<Pair<Int, String>> { it.first }.thenBy(Utf8Order) { it.second })
        .map { it.second }
}

/**
 * Every file under the directory [root] the ignore rules allow, relative to it and in UTF-8 order: what the `@`
 * picker offers. It is the walk `grep` and `glob` take, so the picker lists what `glob` would find.
 */
public suspend fun workspaceFiles(
    files: SearchFiles,
    root: SearchRoot,
): List<String> {
    val prefix = child(root.path, "")
    return SearchWalk(files)
        .files(root)
        .map { it.removePrefix(prefix) }
        .sortedWith(Utf8Order)
}
