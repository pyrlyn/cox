package cox.cli

import cox.config.findGitRoot
import cox.memory.projectSlug
import cox.protocol.StoreException
import cox.render.ThemeFile
import cox.render.themeCatalog
import cox.sandbox.PosixConfinedFiles
import cox.store.SqliteStore
import cox.store.TreeRow
import cox.store.projectTotals
import cox.store.sessionsTree
import cox.tools.workspaceFiles
import cox.tui.projectHeader
import cox.tui.sessionEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.io.files.Path

// The lists the terminal UI's pickers offer, read once as a session opens, as the archive read them. Each fails open
// to an empty list: a missing store or an unreadable folder must not stop the UI from starting.

/** The recent sessions `/resume` looks through for this project's own. */
private const val SESSION_WINDOW = 200

/** The `@` picker's rows: the files under [cwd] the ignore rules allow, walked as `glob` walks them. */
internal suspend fun atFiles(cwd: String): List<String> =
    withContext(Dispatchers.IO) { workspaceFiles(PosixConfinedFiles, cwd) }

/**
 * `/resume`'s rows as `(id, row)`: the project's totals as a header, then every stored session whose folder is in the
 * project (the enclosing git checkout, else [cwd]), forks and handoffs nested under their parent.
 */
internal suspend fun projectSessions(
    home: Path,
    cwd: String,
    nowSecs: Long,
): List<Pair<String, String>> =
    try {
        val store = SqliteStore.open(home)
        try {
            val project = (findGitRoot(Path(cwd)) ?: Path(cwd)).toString()
            val kept = store.sessionsTree(SESSION_WINDOW).filter { within(it.info.cwd, project) }
            if (kept.isEmpty()) emptyList() else listOf(header(store, cwd, kept.size)) + kept.map { row(it, nowSecs) }
        } finally {
            store.close()
        }
    } catch (_: StoreException) {
        emptyList()
    }

/** The theme catalog: the built-ins, then the `.toml` files in `<cox home>/themes`. */
internal fun themesOf(home: Path): List<Pair<String, ThemeFile>> = themeCatalog(Path(home, "themes"))

/** The header row, which no session id answers; without the ledger's totals it counts the rows listed. */
private suspend fun header(
    store: SqliteStore,
    cwd: String,
    kept: Int,
): Pair<String, String> {
    val slug = projectSlug(cwd)
    val totals =
        try {
            store.projectTotals(slug).let { it.sessions to it.costUsd }
        } catch (_: StoreException) {
            kept.toLong() to 0.0
        }
    return "" to projectHeader(slug, totals.first, totals.second)
}

private fun row(
    tree: TreeRow,
    nowSecs: Long,
): Pair<String, String> {
    val info = tree.info
    return info.id to sessionEntry(tree.depth, info.title, info.cwd, ageOf(info.updatedAt, nowSecs), info.costUsd)
}

/** Whether [folder] is [project] or inside it, by whole path components. */
private fun within(
    folder: String,
    project: String,
): Boolean = folder == project || folder.startsWith(project.trimEnd('/') + "/")
