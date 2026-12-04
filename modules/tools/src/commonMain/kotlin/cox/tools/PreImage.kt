package cox.tools

import cox.protocol.ArchivePut
import cox.protocol.StoreException
import cox.protocol.ToolCx
import cox.protocol.ToolError
import cox.protocol.ToolException

/**
 * Archives what [path] held before [tool] changes it (nothing, for a new file), so the earlier content can be put
 * back. A tool calls this before it changes anything on disk: a change that could not be archived is not made.
 */
internal suspend fun ToolCx.archivePreImage(
    tool: String,
    path: String,
    bytes: ByteArray,
) {
    try {
        archive.put(ArchivePut(session, call, tool, subject = path, bytes = bytes))
    } catch (_: StoreException) {
        throw ToolException(ToolError.Io)
    }
}
