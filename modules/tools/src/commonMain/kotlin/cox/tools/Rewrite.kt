package cox.tools

import cox.protocol.ToolCx
import cox.protocol.ToolError
import cox.protocol.ToolException
import cox.sandbox.ConfinedFiles
import cox.sandbox.StagedWrite

/**
 * One file of a change that spans several: its confined path, the text it holds (`null`: there is no file) and the
 * text it gets (`null`: the file is removed).
 */
internal class Rewrite(
    val path: String,
    val before: String?,
    val after: String?,
)

/**
 * Writes and removes every rewrite or none. Each earlier text is archived first; every new text is staged next to
 * its target before any target is replaced, so a full disk fails with nothing changed; removals come after every
 * write has landed; and when a step fails, the files already changed get their earlier state back.
 */
internal suspend fun ConfinedFiles.rewriteAll(
    tool: String,
    rewrites: List<Rewrite>,
    cx: ToolCx,
) {
    val roots = cx.workspace.writableRoots
    for (one in rewrites) one.before?.let { cx.archivePreImage(tool, one.path, it.encodeToByteArray()) }
    val writes = rewrites.filter { it.after != null }
    val staged = ArrayList<StagedWrite>(writes.size)
    try {
        for (one in writes) staged += stage(roots, one.path, one.after.orEmpty().encodeToByteArray())
        val written = writes.take(commitWhileTheyLand(staged))
        val done = if (written.size < writes.size) written else written + removeWhileTheyGo(roots, rewrites)
        if (done.size < rewrites.size) {
            putBack(roots, done)
            throw ToolException(ToolError.Io)
        }
    } finally {
        // Closing a write that landed does nothing; closing any other removes its temp file.
        staged.forEach { it.close() }
    }
}

// How many of the staged writes landed before one failed.
private suspend fun commitWhileTheyLand(staged: List<StagedWrite>): Int {
    var landed = 0
    try {
        for (one in staged) {
            one.commit()
            landed++
        }
    } catch (_: ToolException) {
        // The count says which one failed; the caller undoes the ones before it.
    }
    return landed
}

// The removals that went through before one failed.
private suspend fun ConfinedFiles.removeWhileTheyGo(
    roots: List<String>,
    rewrites: List<Rewrite>,
): List<Rewrite> {
    val removed = ArrayList<Rewrite>()
    try {
        for (one in rewrites.filter { it.after == null }) {
            remove(roots, one.path)
            removed += one
        }
    } catch (_: ToolException) {
        // The caller sees fewer than asked and undoes these.
    }
    return removed
}

// Best effort: the archive already holds every earlier text.
private suspend fun ConfinedFiles.putBack(
    roots: List<String>,
    changed: List<Rewrite>,
) {
    for (one in changed.asReversed()) {
        try {
            val before = one.before
            if (before == null) remove(roots, one.path) else write(roots, one.path, before.encodeToByteArray())
        } catch (_: ToolException) {
            // The next file may still be restorable.
        }
    }
}
