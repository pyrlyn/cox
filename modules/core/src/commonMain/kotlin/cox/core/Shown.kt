package cox.core

import cox.protocol.ArchiveRef
import cox.protocol.CallId
import cox.protocol.ContextConfig
import cox.protocol.Risk
import cox.protocol.ToolCall
import cox.protocol.ToolResult

/**
 * What the model sees of the results of one batch. The archive already holds every output whole, so this only
 * decides how much of it a request carries: a repeated read becomes a pointer, a long output its first and last lines.
 */
internal class Shown(
    private val live: Live,
) {
    private val limits =
        live.setup.config.context
            .limits()

    /**
     * [results] as the model sees them, for [calls] in the order it asked. What the batch wrote or ran makes earlier
     * reads stale before its own reads are looked at: these ran beside the writes or after them.
     */
    suspend fun shape(
        calls: List<ToolCall>,
        results: Map<CallId, ToolResult>,
    ): Map<CallId, ToolResult> {
        live.dial { calls.forEach(dedup::invalidate) }
        return calls
            .mapNotNull { call -> results[call.id]?.let { call.id to shaped(call, it) } }
            .toMap()
    }

    // A result that could not be archived says only that; there is nothing to point at.
    private suspend fun shaped(
        call: ToolCall,
        result: ToolResult,
    ): ToolResult {
        val archive = result.archive ?: return result
        return result.copy(visible = repeated(call, result, archive) ?: cut(call, result, archive))
    }

    // `expand` is how a pointer is followed, so its answer never becomes another one.
    private suspend fun repeated(
        call: ToolCall,
        result: ToolResult,
        archive: ArchiveRef,
    ): String? {
        if (!result.ok || call.risk != Risk.READ_ONLY || call.name == EXPAND) return null
        return live.dial { dedup.observe(call, archive.id, rounds, result.visible) }
    }

    // Only command output is folded: an edit has to match what `read` and `grep` showed, line for line.
    private fun cut(
        call: ToolCall,
        result: ToolResult,
        archive: ArchiveRef,
    ): String =
        if (call.name == BASH) {
            VisibleText.folded(result.visible, archive.id, limits)
        } else {
            VisibleText.of(result.visible, archive.id, limits)
        }

    private fun ContextConfig.limits(): VisibleLimits =
        VisibleLimits(toolOutputVisibleBytes, toolOutputHeadLines, toolOutputTailLines)

    private companion object {
        const val BASH = "bash"
        const val EXPAND = "expand"
    }
}
