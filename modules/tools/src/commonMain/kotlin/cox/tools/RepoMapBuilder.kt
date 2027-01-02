package cox.tools

import cox.protocol.RepoMapper
import cox.protocol.ToolException
import cox.protocol.Workspace
import cox.sandbox.ConfinedFiles
import cox.sanitize.DisplayWidth
import cox.sanitize.sanitize
import cox.sanitize.scrub
import cox.sanitize.truncate
import cox.search.workspaceFiles
import cox.syntax.Outlines

// A type alias or a generated signature can run to pages; the map only has to name the thing.
private const val ROW_CHARS = 160

private fun size(text: String): Int = text.encodeToByteArray().size

/**
 * The repo map of a workspace (the archive's `repomap.rs`): each file the walk of `glob` finds, the recently changed
 * ones first, followed by what it defines, until the budget is spent. The text depends on the files, their git order
 * and the budget alone, with no time in it, because it stands in the part of a request that providers cache.
 *
 * Every path goes through [files] with the workspace's own roots, so the map holds nothing `read` would refuse, and the
 * walk neither follows a link nor lists what an ignore file names. [git] runs a read of the repository: `git` in the
 * directory with the arguments, its output or `null`. Without it, or outside a repository, files go in path order.
 */
public class RepoMapBuilder(
    private val files: ConfinedFiles,
    private val outlines: Outlines,
    git: (suspend (cwd: String, args: List<String>) -> String?)? = null,
) : RepoMapper {
    private val recent = git?.let(::RecentChanges)

    override suspend fun map(
        workspace: Workspace,
        budgetBytes: Int,
        admits: (path: String) -> Boolean,
    ): String {
        if (budgetBytes <= 0) return ""
        val roots = workspace.roots
        return try {
            val root = files.confine(roots, workspace.cwd, ".")
            val found = workspaceFiles(SearchConfined(files, roots, root), files.searchRoot(roots, root))
            // A name that could break out of its line, or reorder it, is not one the model can ask for either.
            val shown = found.filter { '\n' !in it && '\t' !in it && sanitize(it) == it && admits(it) }
            val ranked = shown.recentFirst(recent?.under(root).orEmpty())
            render(ranked, budgetBytes) { text(roots, "${root.trimEnd('/')}/$it") }
        } catch (_: ToolException) {
            ""
        }
    }

    // The walked files alone: git also names what was deleted since, and what an ignore file hides.
    private fun List<String>.recentFirst(changed: List<String>): List<String> {
        val known = toHashSet()
        return (changed.filter { it in known } + this).distinct()
    }

    /**
     * A file goes in with its definitions, or by its path alone when these no longer fit, so one large file at the top
     * does not use up the map. The first path that does not fit ends it, and a last line counts what is left.
     */
    private suspend fun render(
        paths: List<String>,
        budgetBytes: Int,
        read: suspend (String) -> String?,
    ): String {
        val out = StringBuilder()
        var left = budgetBytes
        for ((index, path) in paths.withIndex()) {
            val name = "$path\n"
            val entries = read(path)?.let { listOf(name + definitions(path, it), name) } ?: listOf("")
            val fits = entries.firstOrNull { size(it) <= left }
            if (fits == null) {
                out.append("… ${paths.size - index} more files\n")
                break
            }
            out.append(fits)
            left -= size(fits)
        }
        return out.toString()
    }

    private fun definitions(
        path: String,
        content: String,
    ): String =
        outlines.names(path, content).joinToString("") { row ->
            "  ${truncate(scrub(sanitize(row)), ROW_CHARS, "…", DisplayWidth(String::length))}\n"
        }

    // A file over what one `read` shows is mostly data or generated, and a binary has no lines.
    private suspend fun text(
        roots: List<String>,
        path: String,
    ): String? =
        try {
            if (files.info(roots, path).size > VISIBLE_CAP_BYTES) {
                null
            } else {
                files.read(roots, path).takeUnless(::looksBinary)?.decodeToString()
            }
        } catch (_: ToolException) {
            null
        }
}
