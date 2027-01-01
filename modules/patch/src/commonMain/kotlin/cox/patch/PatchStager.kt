package cox.patch

import cox.protocol.ToolError
import cox.protocol.ToolException
import cox.protocol.denied

/** What staging did to one file; [code] is the single letter used in a per-file summary. */
public enum class ChangeStatus(
    public val code: Char,
) {
    /** The file did not exist before. */
    Added('A'),

    /** The file is removed. */
    Deleted('D'),

    /** The file's content moved to another path. */
    Renamed('R'),

    /** The file was edited in place. */
    Modified('M'),
}

/** One file's before and after, staged in memory. */
public data class Change(
    /** The path the content ends up at. */
    val path: String,
    /** The path it came from, when the patch renamed it. */
    val from: String?,
    /** Content before the patch, or `null` for a new file. */
    val before: String?,
    /** Content after the patch, or `null` for a deletion. */
    val after: String?,
) {
    /** The kind of change; a missing [before] wins over a missing [after], as for an empty add. */
    public val status: ChangeStatus
        get() =
            when {
                before == null -> ChangeStatus.Added
                after == null -> ChangeStatus.Deleted
                from != null -> ChangeStatus.Renamed
                else -> ChangeStatus.Modified
            }
}

/**
 * Resolves every op against the content [read] returns (`null` for a missing file), in patch order. Returns the
 * full change set or throws the first error, so nothing is half applied: the caller writes only after this
 * returns. [read] may itself throw `ToolException` to refuse a file (for instance one outside the workspace); that
 * propagates unchanged.
 */
internal class PatchStager(
    private val read: (String) -> String?,
) {
    fun stage(patch: Patch): List<Change> {
        val staged = mutableMapOf<String, Change>()
        // A move touches the path it reads and the one it writes: neither may be another op's.
        val touched = mutableSetOf<String>()
        for (op in patch.ops) {
            for (path in setOfNotNull(op.path, (op as? FileOp.Update)?.moveTo)) {
                if (!touched.add(path)) throw denied("patch touches $path twice")
            }
            staged[op.path] = stageOp(op)
        }
        return staged.entries.sortedBy { it.key }.map { it.value }
    }

    private fun stageOp(op: FileOp): Change =
        when (op) {
            is FileOp.Add -> stageAdd(op)
            is FileOp.Delete -> Change(op.path, null, require(op.path), null)
            is FileOp.Update -> stageUpdate(op)
        }

    private fun stageAdd(op: FileOp.Add): Change {
        if (read(op.path) != null) throw denied("`*** Add File: ${op.path}` but the file already exists")
        // A V4A add ends the file with a newline; the grammar has no way to express one that does not. Zero `+`
        // lines is the one exception: that is an empty file, not a file containing a blank line.
        val after = if (op.lines.isEmpty()) "" else op.lines.joinToString("\n") + "\n"
        return Change(op.path, null, null, after)
    }

    private fun stageUpdate(op: FileOp.Update): Change {
        val before = require(op.path)
        val after = HunkApplier(before).apply(op.hunks)
        return Change(op.moveTo ?: op.path, op.moveTo?.let { op.path }, before, after)
    }

    private fun require(path: String): String = read(path) ?: throw ToolException(ToolError.NotFound)
}

/** Applies every hunk of an update to one file's [content]. */
internal class HunkApplier(
    content: String,
) {
    // Split on `\n` only, as the parser does, so a file's `\r` endings survive untouched.
    private val lines: MutableList<String> = content.split('\n').toMutableList()

    /**
     * Each hunk is located in the region after the previous one, so a patch that edits the same snippet twice
     * still resolves; the error names the 1-based hunk index.
     */
    fun apply(hunks: List<Hunk>): String {
        var cursor = 0
        for ((n, hunk) in hunks.withIndex()) {
            val old = hunk.lines.filter { it !is HunkLine.Add }.map { it.text }
            val new = hunk.lines.filter { it !is HunkLine.Del }.map { it.text }
            val from = seekContext(hunk.context, cursor)
            val at =
                when (val where = place(hunk, old, from)) {
                    is Location.At -> where.index
                    is Location.Miss -> throw ToolException(ToolError.Denied("hunk ${n + 1} ${where.why}"))
                }
            lines.subList(at, at + old.size).clear()
            lines.addAll(at, new)
            cursor = at + new.size
        }
        return lines.joinToString("\n")
    }

    // Codex adds a hunk with only `+` lines at the end of the file. A header names another place, so there the model is
    // asked for the lines around the new ones instead of guessing.
    private fun place(
        hunk: Hunk,
        old: List<String>,
        from: Int,
    ): Location =
        if (old.isEmpty() && !hunk.eof && hunk.context.any { it.isNotBlank() }) {
            Location.Miss(ONLY_ADDS)
        } else {
            HunkLocator(lines).locate(old, from, eof = hunk.eof || old.isEmpty())
        }

    // A header that is not found is skipped rather than fatal: it is a locator hint, and the hunk body itself is
    // the real anchor.
    private fun seekContext(
        context: List<String>,
        start: Int,
    ): Int {
        var at = start
        for (header in context.filter { it.isNotBlank() }) {
            val hit = lines.subList(at, lines.size).indexOfFirst { it.trim() == header.trim() }
            if (hit >= 0) at += hit + 1
        }
        return at
    }

    private companion object {
        const val ONLY_ADDS =
            "has only `+` lines: add the unchanged lines around them, or drop the `@@` header to add them at the end " +
                "of the file"
    }
}
