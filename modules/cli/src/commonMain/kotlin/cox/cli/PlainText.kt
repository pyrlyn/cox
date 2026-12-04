package cox.cli

import cox.protocol.ItemKind
import cox.protocol.Level
import cox.protocol.StopReason
import cox.protocol.ToolResult
import cox.render.rustLines
import cox.sanitize.sanitize

/** What the plain surface makes of the session's text: labels, flattened tables, a tool result's head and tail. */
internal object PlainText {
    /** Lines of a tool result shown from each end; the rest is counted. */
    private const val HEAD_TAIL = 3
    private const val SHOWN_WHOLE = 2 * HEAD_TAIL

    /** A table's header row and the rule under it. */
    private const val TABLE_HEAD = 2

    /**
     * The label and opening text of a started item printed whole when it is done; `null` for an item shown some other
     * way or not at all. A tool call's signature is kept as an empty signed thinking item for the provider's history:
     * a replay token, not something the model said, while a streamed thought starts empty but unsigned.
     */
    fun buffered(
        kind: ItemKind,
        fullThinking: Boolean,
    ): Pair<String, String>? =
        when {
            kind is ItemKind.AssistantMessage -> "cox" to kind.text
            kind !is ItemKind.Thinking || !fullThinking -> null
            kind.text.isEmpty() && kind.signature != null -> null
            else -> "thinking" to kind.text
        }

    fun levelLabel(level: Level): String =
        when (level) {
            Level.INFO -> "notice"
            Level.WARN -> "warning"
            Level.BUDGET -> "budget"
            Level.SECURITY -> "security"
        }

    /** Why a turn stopped, or `null` when it simply ended. */
    fun stopText(stop: StopReason): String? =
        when (stop) {
            StopReason.EndTurn -> null
            StopReason.MaxTurns -> "max turns reached"
            StopReason.Interrupted -> "interrupted"
            StopReason.Budget -> "budget cap reached"
            is StopReason.Refusal -> "refused: ${stop.detail}"
            StopReason.Error -> "error"
        }

    /** `ok, N lines` and the first and last [HEAD_TAIL] lines, indented. */
    fun resultLines(result: ToolResult): Pair<String, List<String>> {
        val lines = rustLines(sanitize(result.visible))
        val state = if (result.ok) "ok" else "failed"
        val plural = if (lines.size == 1) "" else "s"
        var label = "$state, ${lines.size} line$plural"
        // Every result is archived; only a shortened one needs pointing at.
        val archive = result.archive?.takeIf { result.bytes > result.visible.encodeToByteArray().size }
        if (archive != null) label += ", full output: cox expand ${archive.id.value}"
        val shown =
            if (lines.size <= SHOWN_WHOLE) {
                lines
            } else {
                lines.take(HEAD_TAIL) + "(${lines.size - SHOWN_WHOLE} more lines)" + lines.takeLast(HEAD_TAIL)
            }
        return label to shown.map { "  $it" }
    }

    /** A markdown table becomes one `Header: value; …` line per row: pipes and dashes read aloud are noise. */
    fun flattenTables(text: String): String {
        val lines = rustLines(text)
        val out = mutableListOf<String>()
        var i = 0
        while (i < lines.size) {
            if (!isRow(lines[i]) || lines.getOrNull(i + 1)?.let(::isRule) != true) {
                out += lines[i++]
                continue
            }
            val head = cells(lines[i])
            i += TABLE_HEAD
            while (i < lines.size && isRow(lines[i])) {
                out += head.zip(cells(lines[i++])).joinToString("; ") { (h, v) -> "$h: $v" }
            }
        }
        return out.joinToString("\n")
    }

    private fun isRow(line: String): Boolean = line.trim().let { it.length > 1 && it.startsWith('|') }

    private fun isRule(line: String): Boolean =
        isRow(line) && '-' in line && line.trim().all { it == '|' || it == '-' || it == ':' || it == ' ' }

    private fun cells(line: String): List<String> =
        line
            .trim()
            .trim('|')
            .split('|')
            .map { it.trim() }
}
