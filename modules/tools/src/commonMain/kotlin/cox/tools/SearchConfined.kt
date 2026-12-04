package cox.tools

import cox.protocol.ToolError
import cox.protocol.ToolException
import cox.sandbox.ConfinedFiles
import cox.sandbox.EntryKind
import cox.search.SearchEntry
import cox.search.SearchFiles
import cox.search.SearchKind
import cox.search.SearchRoot

/**
 * The search engine's view of the tree: every list, read and stat goes through [files] with the call's [roots].
 * A failure at the [root] the model named is the call's failure. A failure anywhere below it, such as an entry swapped
 * for a symlink after it was listed, only drops that entry, as the archive's walk skipped an unreadable one.
 */
internal class SearchConfined(
    private val files: ConfinedFiles,
    private val roots: List<String>,
    private val root: String,
) : SearchFiles {
    override suspend fun list(dir: String): List<SearchEntry>? =
        guarded(dir) { files.list(roots, dir).map { SearchEntry(it.name, it.kind.searchKind) } }

    override suspend fun read(path: String): ByteArray? = guarded(path) { files.read(roots, path) }

    override suspend fun modifiedNanos(path: String): Long? = guarded(path) { files.info(roots, path).modifiedNanos }

    private inline fun <T> guarded(
        path: String,
        block: () -> T,
    ): T? =
        if (path == root) {
            block()
        } else {
            try {
                block()
            } catch (_: ToolException) {
                null
            }
        }
}

private val EntryKind.searchKind: SearchKind
    get() =
        when (this) {
            EntryKind.FILE -> SearchKind.FILE

            EntryKind.DIRECTORY -> SearchKind.DIRECTORY

            // A symlink is never followed, so to the search it is neither a file nor a directory.
            EntryKind.SYMLINK, EntryKind.OTHER -> SearchKind.OTHER
        }

/**
 * Where a search starts: [path], a result of `confine`, with what it is and the directories between the workspace
 * root that holds it and itself, whose ignore files still apply. A missing or refused [path] is the call's failure.
 */
internal suspend fun ConfinedFiles.searchRoot(
    roots: List<String>,
    path: String,
): SearchRoot {
    val kind =
        try {
            list(roots, path)
            SearchKind.DIRECTORY
        } catch (failure: ToolException) {
            // Listing a file is an I/O error; anything else (missing, refused) is the answer.
            if (failure.error != ToolError.Io) throw failure
            if (info(roots, path).kind == EntryKind.FILE) SearchKind.FILE else SearchKind.OTHER
        }
    return SearchRoot(path, kind, ancestors(roots, path))
}

private fun ancestors(
    roots: List<String>,
    path: String,
): List<String> {
    val base =
        roots
            .map { it.trimEnd('/').ifEmpty { "/" } }
            .filter { path.startsWith(joined(it, "")) }
            .maxByOrNull { it.length } ?: return emptyList()
    val between = path.removePrefix(joined(base, "")).split('/').dropLast(1)
    return between.runningFold(base, ::joined)
}

private fun joined(
    dir: String,
    name: String,
): String = if (dir.endsWith('/')) "$dir$name" else "$dir/$name"
