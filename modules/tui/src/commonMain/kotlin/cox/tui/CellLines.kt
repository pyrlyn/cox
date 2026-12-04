package cox.tui

import cox.protocol.Level
import cox.render.Line
import cox.render.Look
import cox.render.Span
import cox.render.Style
import cox.render.renderMarkdown
import cox.render.rustLines
import cox.render.wrap
import cox.sanitize.sanitizeWith

/** Four bytes a token: there is no tokenizer here, and the count is only a hint of the thought's size. */
private const val BYTES_PER_TOKEN = 4

/**
 * [cell] as wrapped lines at [Look.width], for every cell but a tool card ([drawCell]): one renderer for the live
 * region and the scrollback above it. Every string that came from the model, a tool or a file is sanitized here, at
 * the boundary, except a task message's, which was sanitized where its event arrived.
 */
internal fun cellLines(
    cell: Cell,
    look: Look,
): List<Line> = wrap(unwrapped(cell, look), look.width, look.columns)

internal fun dimLine(text: String): Line = Line.styled(text, Style.DIM)

internal fun Look.clean(text: String): String = sanitizeWith(text, marks)

private fun unwrapped(
    cell: Cell,
    look: Look,
): List<Line> =
    when (cell) {
        is Cell.User -> userLines(cell, look)

        is Cell.Assistant -> renderMarkdown(look.clean(cell.text), look)

        is Cell.Thinking -> thinkingLines(cell, look)

        // A card draws through [drawCell]; only a plan-mode refusal, which is no card, reaches the lines.
        is Cell.Tool -> listOf(plannedLine(cell, look))

        is Cell.Notice -> noticeLines(cell, look)

        is Cell.Error -> errorLines(cell, look)

        is Cell.Summary -> summaryLines(cell, look)

        is Cell.TaskMessage -> taskLines(cell, look)
    }

private fun userLines(
    cell: Cell.User,
    look: Look,
): List<Line> {
    val g = look.glyphs
    return listOf(Line.styled("${g.user} ${look.clean(cell.text)}", Style.BOLD)) +
        cell.attachments.map { dimLine("  ${g.attach} ${look.clean(it)}") }
}

/** Folded, one count line until `Ctrl+T`; shown, every line under the thought glyph. */
private fun thinkingLines(
    cell: Cell.Thinking,
    look: Look,
): List<Line> {
    val g = look.glyphs
    if (look.showThinking) return rustLines(look.clean(cell.text)).map { dimLine("${g.think} $it") }
    val tokens = cell.text.encodeToByteArray().size / BYTES_PER_TOKEN
    val verb = if (cell.finished) "thought" else "thinking${g.ellipsis}"
    return listOf(dimLine("${g.think} $verb (~$tokens tokens ${g.sep} Ctrl+T)"))
}

/** The level tag on the first line, its width in spaces on the rest, so the text stays in one column. */
private fun noticeLines(
    cell: Cell.Notice,
    look: Look,
): List<Line> {
    val colors = look.colors
    val style =
        when (cell.level) {
            Level.INFO -> Style.DIM
            Level.WARN -> Style(fg = colors.warn)
            Level.BUDGET -> Style(fg = colors.accent)
            Level.SECURITY -> Style(fg = colors.error)
        }
    val tag = "[${cell.level.name.lowercase()}] "
    val pad = " ".repeat(look.columns.of(tag))
    return rustLines(look.clean(cell.text)).mapIndexed { i, l -> Line.styled("${if (i == 0) tag else pad}$l", style) }
}

private fun errorLines(
    cell: Cell.Error,
    look: Look,
): List<Line> {
    val ended = if (cell.fatal) " (session ended)" else ""
    return listOf(Line.styled("${look.glyphs.fail} ${look.clean(cell.text)}$ended", Style(fg = look.colors.error)))
}

private fun summaryLines(
    cell: Cell.Summary,
    look: Look,
): List<Line> {
    val d = look.glyphs.dash
    return listOf(dimLine("$d compacted; earlier turns summarised as $d")) +
        rustLines(look.clean(cell.text)).map { dimLine("  $it") }
}

/** Styled like an agent's question in the approval modal: a bold prefix in the agent colour, then the text. */
private fun taskLines(
    cell: Cell.TaskMessage,
    look: Look,
): List<Line> {
    val prefix = if (cell.fromTask) "${cell.label} says: " else "→ ${cell.label}: "
    val pad = " ".repeat(look.columns.of(prefix))
    val lead = Style.BOLD.fg(look.colors.agent)
    return rustLines(cell.text).mapIndexed { i, l ->
        if (i == 0) Line(listOf(Span(prefix, lead), Span(l))) else Line.raw("$pad$l")
    }
}
