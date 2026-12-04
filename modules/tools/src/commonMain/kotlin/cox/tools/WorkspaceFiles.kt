package cox.tools

import cox.protocol.ToolException
import cox.sandbox.ConfinedFiles

/**
 * Every file under [root] the ignore rules allow, relative to it and sorted: the `@` picker's rows. It is the walk
 * `glob` takes, through the same confined access, so the picker offers what `glob` would find and never follows a
 * link out of [root]. A [root] that cannot be listed offers nothing rather than stopping the UI.
 */
public suspend fun workspaceFiles(
    files: ConfinedFiles,
    root: String,
): List<String> {
    val roots = listOf(root)
    return try {
        cox.search.workspaceFiles(SearchConfined(files, roots, root), files.searchRoot(roots, root))
    } catch (_: ToolException) {
        emptyList()
    }
}
