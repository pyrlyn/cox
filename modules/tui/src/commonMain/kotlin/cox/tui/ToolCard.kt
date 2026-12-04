package cox.tui

import cox.protocol.Diff
import cox.render.Glyph
import cox.render.Line
import cox.render.Look
import cox.render.Style
import cox.render.diffCounts
import cox.render.diffLines
import cox.render.fileToken
import cox.render.highlightLines
import cox.render.rustLines
import cox.render.wrap

private const val TICKS_PER_TENTH = 10

/** How a plan-mode refusal reaches a tool result: the core prefixes `permission denied: ` to the mode's reason. */
private const val PLAN_DENIAL = "permission denied: plan mode"

/** Tools whose subject is the one file they read or change, so their output is that file's source. */
private val FILE_TOOLS = setOf("read", "write", "edit", "apply_patch")

/** A tool card's stage; the card's colour and its last row follow it. */
public enum class CardStage {
    /** No result yet: the rail spins and the last row is the clock. */
    Pending,

    /** Succeeded: long output folds. */
    Done,

    /** Failed: drawn in the error colour, the output shown whole so the reason is never hidden. */
    Failed,
}

/** The header's parts: `{icon} {title} {subject}` and the [meta] items after it, separated by the glyph set's dot. */
public data class CardHeader(
    public val icon: String?,
    public val title: String,
    public val subject: String,
    public val meta: List<String>,
    /** The subject is a file path the surface links (OSC 8) where it is drawn whole. */
    public val linksSubject: Boolean = false,
)

/** Whether a long output folds, and the row that stands in for its middle when it does. */
public class CardFolding(
    /** The output is shown whole: `Ctrl+E` opened this card. */
    public val expanded: Boolean,
    private val hint: String,
    private val ellipsis: String,
) {
    /** The row standing in for [hidden] folded lines: `… N more lines`, then how to open them. */
    public fun hint(hidden: Int): Line = dimLine("$ellipsis $hidden more lines$hint")
}

/**
 * Everything a tool card shows, worked out from the cell without drawing it, so the card widget gets plain inputs:
 * the [header], the output [body] (highlighted when it is a file), how it folds, the [diff] under the output, and the
 * [last] row: the footer once there is a result, the clock while [CardStage.Pending].
 */
public class CardParts(
    public val stage: CardStage,
    public val header: CardHeader,
    public val body: List<Line>,
    public val folding: CardFolding,
    public val diff: List<Line>,
    public val last: Line,
)

/** How one cell draws: plain lines, or a tool card's parts for the card widget. */
public sealed interface CellDraw {
    /** Wrapped lines at the look's width. */
    public data class Lines(
        public val lines: List<Line>,
    ) : CellDraw

    /** A tool card. */
    public class Card(
        public val parts: CardParts,
    ) : CellDraw
}

/** [cell] as the surface draws it: a tool call as a card, every other cell (and a plan-mode refusal) as lines. */
public fun drawCell(
    cell: Cell,
    look: Look,
): CellDraw {
    val result = (cell as? Cell.Tool)?.result
    val planned = result != null && !result.ok && result.visible.startsWith(PLAN_DENIAL)
    return if (cell is Cell.Tool && !planned) {
        CellDraw.Card(cardParts(cell, look))
    } else {
        CellDraw.Lines(cellLines(cell, look))
    }
}

/** Plan mode refusing a write is the mode working, not a failure: one dim line saying what would have run. */
internal fun plannedLine(
    cell: Cell.Tool,
    look: Look,
): Line {
    val g = look.glyphs
    return Line.styled(
        "${g[Glyph.PLAN]} planned: ${look.clean(cell.call.name)} ${look.clean(cell.call.subject)}",
        Style(fg = look.colors.dim),
    )
}

/**
 * The parts of a tool card. The user's own `!` line reads as the shell prompt it is; a failed call, or the one card
 * `Ctrl+E` opened, shows its whole output; the footer says how to see the archived rest and how to undo a change.
 */
public fun cardParts(
    cell: Cell.Tool,
    look: Look,
): CardParts {
    val r = cell.result
    val g = look.glyphs
    val output = rustLines(look.clean(cell.output))
    val stage =
        when {
            r == null -> CardStage.Pending
            r.ok -> CardStage.Done
            else -> CardStage.Failed
        }
    val hint =
        if (look.expandLast == false) {
            " ${g.sep} Ctrl+E"
        } else {
            r?.archive?.let { " ${g.sep} /expand ${it.id}" }.orEmpty()
        }
    val header =
        CardHeader(
            icon = if (cell.user) null else g.tool,
            title = if (cell.user) "$" else look.clean(cell.call.name),
            subject = look.clean(cell.call.subject),
            meta = meta(cell, output, look),
            linksSubject = !cell.user && cell.call.name in FILE_TOOLS,
        )
    val diff = r?.diff?.let { diffLines(Diff(it.path, look.clean(it.unified)), look) }.orEmpty()
    return CardParts(
        stage = stage,
        header = header,
        body = body(cell, output, look),
        folding = CardFolding(look.expandLast == true, hint, g.ellipsis),
        diff = wrap(diff, look.width, look.columns),
        last = footer(cell, look) ?: dimLine(clock(cell, look)),
    )
}

/** The header's tail: the diffstat, the time, and the exit code bash already printed. */
private fun meta(
    cell: Cell.Tool,
    output: List<String>,
    look: Look,
): List<String> {
    val r = cell.result ?: return emptyList()
    val stat = r.diff?.let { diffCounts(it.unified) }?.let { (a, d) -> "+$a ${look.glyphs.minus}$d" }
    val exit = bashExit(output).takeIf { cell.call.name == "bash" }?.let { "exit $it" }
    return listOfNotNull(stat, "${r.durationMs}ms", exit)
}

/**
 * The exit code bash appends to its own output (`[exit <code> in <ms>ms]`), read back from the last line, so the
 * header shows exactly what the tool told the model.
 */
private fun bashExit(output: List<String>): String? {
    val rest =
        output
            .lastOrNull()
            ?.trim()
            ?.takeIf { it.startsWith("[exit ") }
            ?.removePrefix("[exit ")
    return rest?.takeIf { " in " in it }?.substringBefore(" in ")
}

/** A tool that prints a file prints source: highlighted by the subject's extension. */
private fun body(
    cell: Cell.Tool,
    output: List<String>,
    look: Look,
): List<Line> {
    val token =
        cell.call.name
            .takeIf { it in FILE_TOOLS }
            ?.let { fileToken(cell.call.subject) }
    return if (token != null) highlightLines(token, output, look) else output.map(Line::raw)
}

private fun footer(
    cell: Cell.Tool,
    look: Look,
): Line? {
    val r = cell.result ?: return null
    val g = look.glyphs
    val mark = if (r.ok) g.ok else g.fail
    val expand = r.archive?.let { " ${g.sep} cox expand ${it.id}" }.orEmpty()
    val undo = if (r.ok && r.diff != null) " ${g.sep} /undo" else ""
    return dimLine("$mark ${r.bytes}B ${r.durationMs}ms$expand$undo")
}

/** Elapsed tenths of a second while pending, or a word that does not move under reduced motion. */
private fun clock(
    cell: Cell.Tool,
    look: Look,
): String {
    val elapsed = (look.tick - cell.started).coerceAtLeast(0)
    return if (look.still) "running" else "${elapsed / TICKS_PER_TENTH}.${elapsed % TICKS_PER_TENTH}s"
}
