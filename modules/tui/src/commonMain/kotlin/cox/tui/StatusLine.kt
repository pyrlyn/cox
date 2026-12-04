package cox.tui

import cox.protocol.Event
import cox.render.Line
import cox.render.Span
import cox.render.Style

/** One status segment: its text, and whether it stays when the row is too narrow. */
internal data class Segment(
    val keep: Boolean,
    val text: String,
)

/** One status segment as drawn: its spans, and whether it stays when the row is too narrow. */
public class StatusPart(
    public val keep: Boolean,
    public val content: Line,
)

/** The status row as lines any surface draws; fitting it to a width is the surface's job. */
public object StatusLine {
    /** The separator between two segments. */
    public fun separator(state: State): String = " ${state.glyphs.sep} "

    /**
     * The segments in display order, empty ones left out: `ctx`'s bar has the cached share in the accent colour, and
     * `$` turns the warning colour past the cap's warning share.
     */
    public fun parts(state: State): List<StatusPart> =
        segments(state).filter { it.text.isNotEmpty() }.map { StatusPart(it.keep, Line(spansFor(state, it.text))) }

    /** The whole row as text, nothing dropped: what a surface that cannot redraw prints in its place. */
    public fun text(state: State): String =
        segments(state).map { it.text }.filter { it.isNotEmpty() }.joinToString(separator(state))

    /** Folds the part of [event] the row shows, and nothing else; [update] folds it with the rest. */
    public fun follow(
        state: State,
        event: Event,
    ): Unit = statusOnly(state, event)

    /** The whole row, nothing dropped, dim. */
    public fun line(state: State): Line {
        val sep = Span(separator(state), Style.DIM)
        val spans = mutableListOf<Span>()
        parts(state).forEachIndexed { i, part ->
            if (i > 0) spans += sep
            spans += part.content.spans
        }
        return Line(spans, Style.DIM)
    }

    private fun spansFor(
        state: State,
        text: String,
    ): List<Span> {
        val theme = state.theme
        val s = state.status
        val warnAt = s.budgetCapUsd.coerceAtLeast(0.0) * s.budgetWarnAt.coerceAtLeast(0.0)
        return when {
            text.startsWith("ctx ") -> {
                val bar = text.removePrefix("ctx ")
                val cached = bar.takeWhile { it.toString() == CACHED_CELL }
                listOfNotNull(
                    Span("ctx "),
                    cached.takeIf { it.isNotEmpty() }?.let { Span(it, Style(fg = theme.accent)) },
                    bar.drop(cached.length).takeIf { it.isNotEmpty() }?.let { Span(it, Style(fg = theme.text)) },
                )
            }

            text.startsWith("$") && s.costUsd >= warnAt -> {
                listOf(Span(text, Style(fg = theme.warn)))
            }

            else -> {
                listOf(Span(text))
            }
        }
    }
}
