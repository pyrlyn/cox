package cox.tui

import cox.protocol.ToolCall
import cox.protocol.Why
import cox.protocol.stringOrNull
import cox.render.Line
import cox.render.Span
import cox.render.Style
import cox.render.diffLines
import cox.render.proposedDiff
import cox.sanitize.sanitize

/** The prompt, the proposed diff when there is one, the reason and the keys, for a [width]-column frame. */
internal fun approvalLines(
    state: State,
    open: Modal.Approval,
    width: Int,
): List<Line> {
    val g = state.glyphs
    val call = open.call
    val header = askedBy(state, open.agent, " approve ${sanitize(call.name)} ${sanitize(call.subject)}?")
    val keys =
        when {
            open.editing != null -> " edit> ${sanitize(open.editing)}${g.caret}   Enter runs ${g.sep} Esc cancels"
            editable(call) -> " [y]es  [s]ession  [n]o  [e]dit"
            else -> " [y]es  [s]ession  [n]o"
        }
    return listOf(header) + diffWindow(state, open, width) + Line.styled(" ${reason(open.why)}", Style.DIM) +
        Line.raw(keys)
}

/**
 * The prompt's first line in the warning colour; a subagent's or a server's prompt starts with who asks, in the
 * agent colour.
 */
internal fun askedBy(
    state: State,
    agent: String?,
    text: String,
): Line {
    val bold = Style.BOLD
    val asks = agent?.let { Span(" ${sanitize(it)} asks:", bold.fg(state.theme.agent)) }
    return Line(listOfNotNull(asks, Span(text)), bold.fg(state.theme.warn))
}

/** [DIFF_ROWS] rows of the proposed diff from the scroll position, with a dim count of the rows above and below. */
private fun diffWindow(
    state: State,
    open: Modal.Approval,
    width: Int,
): List<Line> {
    val rows = proposedRows(state, open.call, width)
    val top = open.scroll.coerceIn(0, (rows.size - DIFF_ROWS).coerceAtLeast(0))
    val below = rows.size - top - DIFF_ROWS
    val ellipsis = state.glyphs.ellipsis
    return listOfNotNull(Line.styled("  $ellipsis $top lines above", Style.DIM).takeIf { top > 0 }) +
        rows.drop(top).take(DIFF_ROWS) +
        listOfNotNull(Line.styled("  $ellipsis $below more lines", Style.DIM).takeIf { below > 0 })
}

/** The `edit` tool's input fields the proposed diff is made of. */
private val EDIT_FIELDS = listOf("path", "old", "new")

/**
 * An `edit` call's `old` to `new` through the edit card's diff lines, shown even while `Ctrl+O` hides diffs: this is
 * what `y` writes. A trailing newline on both sides keeps the no-newline marker out of a snippet that ends mid-file.
 */
internal fun proposedRows(
    state: State,
    call: ToolCall,
    width: Int,
): List<Line> {
    val fields = EDIT_FIELDS.mapNotNull { call.input.stringOrNull(it)?.let(::sanitize) }
    if (call.name != "edit" || fields.size < EDIT_FIELDS.size) return emptyList()
    val (path, old, new) = fields
    val eol = { s: String -> if (s.endsWith('\n')) s else "$s\n" }
    return diffLines(proposedDiff(path, eol(old), eol(new)), state.look(width).copy(showDiffs = true))
}

private fun reason(why: Why): String =
    when (why) {
        is Why.RuleAsk -> "rule ${sanitize(why.rule)} asks"
        is Why.Risk -> "${spoken(why.risk)} risk needs approval"
        is Why.SandboxDenied -> "sandbox denied: ${sanitize(why.detail)}"
        is Why.Policy -> "approval policy ${spoken(why.policy)}"
    }

/** An enum as the archive printed it: its variant name run together in lower case, `READ_ONLY` as `readonly`. */
private fun spoken(value: Enum<*>): String = value.name.replace("_", "").lowercase()
