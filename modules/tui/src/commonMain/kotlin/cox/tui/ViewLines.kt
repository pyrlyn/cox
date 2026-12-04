package cox.tui

import cox.render.Line
import cox.render.Span
import cox.render.Style
import cox.sanitize.sanitize

/** Queued messages shown one per row before the rest collapse to `+n`: enough to see what comes next. */
private const val QUEUE_SHOWN = 3

/** The empty composer shows up to this many key hints, and never fewer than [HINTS_KEPT] for want of room. */
private const val HINTS_SHOWN = 5
private const val HINTS_KEPT = 3

/** The action `Ctrl+E` runs over the theme picker. */
private const val THEME_EDIT = "theme.edit"

/** `" · "` between two help entries: the width a later entry adds besides its own. */
private const val HELP_GAP = 3

private const val THEME_EDIT = "theme.edit"

/**
 * One dim `⏸` row per queued message, oldest first, past [QUEUE_SHOWN] a `+n` row. A queued message is a label here,
 * not a place to read it, so only its first line shows, sanitized like any text the view did not type itself.
 */
public fun queueLines(state: State): List<Line> {
    val style = Style(fg = state.theme.dim)
    val rows = state.queue.take(QUEUE_SHOWN).map { Line.styled(" ⏸ ${sanitize(it.lineSequence().first())}", style) }
    val more = state.queue.size - QUEUE_SHOWN
    return if (more > 0) rows + Line.styled(" ⏸ +$more", style) else rows
}

/**
 * The empty composer's row: the context's first keymap rows, one per action as bound now, dim. Up to five, fewer
 * when they would not fit [width], never under three. The room is counted in columns (the archive counted bytes).
 */
public fun hintLine(
    state: State,
    width: Int,
): Line {
    val sep = " ${state.glyphs.sep} "
    // `Ctrl+E` edits a theme only over the theme picker, which a later slice brings with its own hint, so no other
    // modal advertises it.
    val rows = state.keymap.rows(state.context()).filter { it.second != THEME_EDIT }
    val actions = rows.filterIndexed { i, row -> i == 0 || rows[i - 1].second != row.second }
    val text = StringBuilder()
    for ((n, row) in actions.take(HINTS_SHOWN).withIndex()) {
        val hint = "${row.first} ${actionLabel(row.second)}"
        val next = if (n == 0) hint else "$sep$hint"
        if (n >= HINTS_KEPT && state.columns.of(text.toString() + next) > width) break
        text.append(next)
    }
    return Line.styled(text.toString(), Style(fg = state.theme.dim))
}

/**
 * `?`'s overlay: the keymap grouped by context, each context's rows flowed into lines of [width] with the key in the
 * accent colour and its action dim.
 */
public fun helpLines(
    state: State,
    width: Int,
): List<Line> {
    val g = state.glyphs
    val dim = Style(fg = state.theme.dim)
    val out = mutableListOf(Line.styled(" keys ${g.sep} Esc or ? closes", Style.BOLD))
    for (context in KeyContext.entries) {
        out += Line.styled(" ${context.label}", Style.BOLD)
        var spans = mutableListOf<Span>()
        var used = 0
        for ((key, action) in state.keymap.rows(context)) {
            val label = actionLabel(action)
            val cell = state.columns.of(key) + 1 + state.columns.of(label)
            if (used > 0 && used + HELP_GAP + cell > width) {
                out += Line(spans)
                spans = mutableListOf()
                used = 0
            }
            spans += if (used == 0) Span("   ") else Span(" ${g.sep} ", dim)
            spans += Span(key, Style(fg = state.theme.accent))
            spans += Span(" $label", dim)
            used += HELP_GAP + cell
        }
        out += Line(spans)
    }
    return out
}
