package cox.search

private const val GIT = ".git"
private const val GITIGNORE = ".gitignore"
private const val IGNORE = ".ignore"

/** The ignore files of one directory, and whether it is the top of a git repository. */
private class IgnoreLevel(
    val dir: String,
    val ignore: IgnoreRules?,
    val gitignore: IgnoreRules?,
    val hasGit: Boolean,
) {
    fun relative(path: String): List<String> = path.removePrefix(child(dir, "")).split('/')
}

/**
 * Whether the levels, outermost first, ignore [path]. The nearest level with an opinion wins; a `.ignore` opinion
 * beats any `.gitignore` one; and `.gitignore` files above the nearest directory holding `.git` belong to another
 * repository, so they stop applying there.
 */
private fun List<IgnoreLevel>.ignores(
    path: String,
    directory: Boolean,
): Boolean {
    var fromIgnore = IgnoreMatch.NONE
    var fromGit = IgnoreMatch.NONE
    var sawGit = false
    for (level in asReversed()) {
        val parts = level.relative(path)
        if (fromIgnore == IgnoreMatch.NONE) fromIgnore = level.ignore?.match(parts, directory) ?: IgnoreMatch.NONE
        if (!sawGit && fromGit == IgnoreMatch.NONE) {
            fromGit = level.gitignore?.match(parts, directory) ?: IgnoreMatch.NONE
        }
        sawGit = sawGit || level.hasGit
    }
    val decided = if (fromIgnore == IgnoreMatch.NONE) fromGit else fromIgnore
    return decided == IgnoreMatch.IGNORE
}

/**
 * The walk `grep` and `glob` share: every regular file under a root in path order, depth first. `.gitignore` and
 * `.ignore` files are honoured at every level whether or not a `.git` directory sits above them, because a tree the
 * agent is handed may not be a repository at all. Hidden files are included. A `.git` entry is skipped at any depth:
 * it is git's own store, never a source a blind walk should list. Symbolic links are never followed and never
 * yielded. The global excludes file and `.git/info/exclude` are not read: they live outside the tree or inside the
 * skipped store.
 */
public class SearchWalk(
    private val files: SearchFiles,
) {
    /** The files under [root]; a [root] that is a file is the one result, whatever an ignore file says. */
    public suspend fun files(root: SearchRoot): List<String> =
        when (root.kind) {
            SearchKind.FILE -> {
                listOf(root.path)
            }

            SearchKind.OTHER -> {
                emptyList()
            }

            SearchKind.DIRECTORY -> {
                val levels = root.ancestors.map { level(it, files.list(it).orEmpty()) }
                buildList { visit(root.path, levels, this) }
            }
        }

    private suspend fun visit(
        dir: String,
        outer: List<IgnoreLevel>,
        found: MutableList<String>,
    ) {
        val entries = files.list(dir) ?: return
        val levels = outer + level(dir, entries)
        for (entry in entries.filter { it.name != GIT }) {
            val path = child(dir, entry.name)
            when (entry.kind) {
                SearchKind.FILE -> {
                    if (!levels.ignores(path, directory = false)) found += path
                }

                SearchKind.DIRECTORY -> {
                    if (!levels.ignores(path, directory = true)) visit(path, levels, found)
                }

                SearchKind.OTHER -> {}
            }
        }
    }

    private suspend fun level(
        dir: String,
        entries: List<SearchEntry>,
    ): IgnoreLevel =
        IgnoreLevel(
            dir = dir,
            ignore = rules(dir, entries, IGNORE),
            gitignore = rules(dir, entries, GITIGNORE),
            hasGit = entries.any { it.name == GIT },
        )

    private suspend fun rules(
        dir: String,
        entries: List<SearchEntry>,
        name: String,
    ): IgnoreRules? {
        if (entries.none { it.name == name && it.kind == SearchKind.FILE }) return null
        return files.read(child(dir, name))?.let { IgnoreRules.parse(it.decodeToString()) }
    }
}
