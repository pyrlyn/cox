package cox.sandbox

import cox.protocol.ToolError
import cox.protocol.ToolException

/**
 * A temp file written next to its target, holding the descriptor of the directory that was checked when it was
 * staged; the rename and the cleanup are both relative to it, so a later swap of the path cannot redirect them.
 */
internal class PosixStaged(
    private val dir: Int,
    private val temp: String,
    private val name: String,
) : StagedWrite {
    private var committed = false
    private var closed = false

    override suspend fun commit() {
        if (closed || renameAt(dir, temp, name) != 0) throw ToolException(ToolError.Io)
        committed = true
    }

    override fun close() {
        if (closed) return
        closed = true
        // Nothing to report from a failed cleanup: the temp file is a hidden sibling no reader picks up.
        if (!committed) unlinkAt(dir, temp)
        closeDescriptor(dir)
    }
}
