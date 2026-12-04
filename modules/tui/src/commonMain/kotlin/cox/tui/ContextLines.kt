package cox.tui

import cox.render.Color
import cox.render.Glyphs
import cox.render.Line
import cox.render.Span
import cox.render.Style
import cox.render.Theme
import kotlin.math.roundToLong

/** The bar's widest run of cells; a narrower terminal shrinks it. */
private const val BAR = 48

/** The bar's indent and the column left free after it. */
private const val BAR_MARGIN = 2

private const val LABEL_COLUMNS = 12
private const val COUNT_COLUMNS = 9
private const val PERCENT = 100L

/** Half the whole, added before dividing, rounds a part's edge to the nearest cell. */
private const val HALF = 2

/** One part of the window: its legend label, the fill that tells it apart without colour, its colour and tokens. */
private data class Part(
    val label: String,
    val fill: Char,
    val color: Color,
    val tokens: Long,
)

/**
 * `/context`: the last request's window and the share of it in use, one bar split into system, tools, instructions
 * and history, and a legend row per part. The split is the core's `:tokens` estimate of the request, so the parts are
 * rescaled to [Status.contextUsed], the provider's count once a call reported one, and the bar's filled length is the
 * share. Each part has its own fill character, so the split still reads without colour and in ASCII. The colours are
 * the theme roles nearest the desktop's context colours: `dim` for system, `accent` for tools, `tool` for
 * instructions, `user` for history.
 */
public fun contextLines(
    status: Status,
    g: Glyphs,
    theme: Theme,
    width: Int,
): List<Line> {
    val sep = g.sep
    val b = status.context ?: return listOf(Line.styled(" context $sep no request sent yet", Style.BOLD))
    val used = status.contextUsed().toLong()
    val window = b.window?.takeIf { it > 0 }?.toLong()
    val header =
        if (window != null) {
            " context $sep $used of $window tokens $sep ${used * PERCENT / window}%"
        } else {
            " context $sep $used tokens $sep window unknown"
        }
    val scale = used.toDouble() / b.total.coerceAtLeast(1)
    val parts =
        listOf(
            Part("system", ':', theme.dim, b.system.toLong()),
            Part("tools", '#', theme.accent, b.tools.toLong()),
            Part("instructions", '+', theme.tool, b.instructions.toLong()),
            Part("history", '=', theme.user, b.history.toLong()),
        ).map { it.copy(tokens = (it.tokens * scale).roundToLong()) }
    val legend =
        parts.map {
            Line(
                listOf(
                    Span(" ${it.fill} ", Style(fg = it.color)),
                    Span("${it.label.padEnd(LABEL_COLUMNS)} ${it.tokens.toString().padStart(COUNT_COLUMNS)}"),
                ),
            )
        }
    val cached = "   ${"cached".padEnd(LABEL_COLUMNS)} ${b.cached.toString().padStart(COUNT_COLUMNS)}"
    val bar = bar(parts, (width - BAR_MARGIN).coerceIn(0, BAR), (window ?: used).coerceAtLeast(1), theme)
    return listOf(Line.styled(header, Style.BOLD), bar) + legend + Line.styled(cached, Style.DIM)
}

/** Each part ends at its rounded running total, so the parts never overrun the bar and rounding opens no gap. */
private fun bar(
    parts: List<Part>,
    cells: Int,
    whole: Long,
    theme: Theme,
): Line {
    val spans = mutableListOf(Span(" "))
    var sum = 0L
    var drawn = 0
    for (part in parts) {
        sum += part.tokens
        val edge = ((sum * cells + whole / HALF) / whole).coerceAtMost(cells.toLong()).toInt()
        if (edge > drawn) {
            spans += Span(part.fill.toString().repeat(edge - drawn), Style(fg = part.color))
            drawn = edge
        }
    }
    spans += Span(".".repeat(cells - drawn), Style.DIM.fg(theme.dim))
    return Line(spans)
}
