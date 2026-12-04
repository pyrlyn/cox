package cox.tui

import cox.render.AnsiColor
import cox.render.Depth
import cox.render.Glyphs
import tessera.core.Buffer
import tessera.core.Canvas
import tessera.core.Color
import tessera.core.Line
import tessera.core.Rect
import tessera.core.Span
import tessera.core.Style
import tessera.ui.Theme
import cox.render.Color as CoxColor
import cox.render.Line as CoxLine
import cox.render.Modifier as CoxModifier
import cox.render.Style as CoxStyle
import cox.render.Theme as CoxTheme
import tessera.core.Glyphs as TesseraGlyphs

/**
 * The one place `:render`'s lines, spans and colours become tessera's, every colour mapped to the terminal's [depth]
 * on the way, so the cells, the widgets and the composer share one palette and one depth.
 */
internal class Paint(
    private val depth: Depth,
) {
    /** The link marks of everything this paint drew, for OSC 8. */
    val links: FrameLinks = FrameLinks()

    fun color(c: CoxColor): Color =
        when (val mapped = depth.map(c)) {
            CoxColor.Reset -> Color.Default
            is CoxColor.Indexed -> Color.Indexed(mapped.index)
            is CoxColor.Rgb -> Color.Rgb(mapped.r, mapped.g, mapped.b)
            is AnsiColor -> Color.Ansi(mapped.ordinal)
        }

    fun style(s: CoxStyle): Style =
        Style(
            fg = s.fg?.let(::color),
            bg = s.bg?.let(::color),
            bold = on(s, CoxModifier.BOLD),
            dim = on(s, CoxModifier.DIM),
            italic = on(s, CoxModifier.ITALIC),
            underline = on(s, CoxModifier.UNDERLINED),
            reverse = on(s, CoxModifier.REVERSED),
            strikethrough = on(s, CoxModifier.CROSSED_OUT),
        )

    /** A line's own style goes onto every span, as the archive's renderer laid it under them. */
    fun line(l: CoxLine): Line = Line(l.spans.map { Span(it.text, style(l.style.patch(it.style))) })

    /** [lines] from [from] on, one per row of [area], cut at its width; a linked span's cells are marked in [links]. */
    fun draw(
        buffer: Buffer,
        area: Rect,
        lines: List<CoxLine>,
        from: Int = 0,
    ) {
        val canvas = Canvas(buffer, area)
        for (y in 0 until area.height) {
            val l = lines.getOrNull(from + y) ?: break
            var x = 0
            for ((span, drawn) in l.spans.zip(line(l).spans)) {
                if (x >= area.width) break
                val used = canvas.text(x, y, drawn.text, drawn.style, area.width - x)
                span.link?.let { links.mark(buffer, area.x + x, area.y + y, used, it) }
                x += used
            }
        }
    }

    /** [lines] as a buffer of their own, one row each: a cell's rows for the scrollback or the transcript. */
    fun rows(
        lines: List<CoxLine>,
        width: Int,
    ): Buffer = Buffer(width, lines.size).also { draw(it, Rect(0, 0, width, lines.size), lines) }

    /**
     * cox's theme as the widgets' theme: a tool card's tint is the tool colour, failures the error colour, muted text
     * the dim colour; the glyph set follows cox's, so `--ascii` reaches the widgets too.
     */
    fun theme(
        theme: CoxTheme,
        glyphs: Glyphs,
    ): Theme {
        val fg = { c: CoxColor -> Style(fg = color(c)) }
        return Theme.Default.copy(
            text = fg(theme.text),
            // The archive drew secondary text (a card's footer and clock, the status separators) dim in the
            // terminal's own colour, never in a grey of its own.
            muted = Style(dim = true),
            accent = fg(theme.accent),
            info = fg(theme.tool),
            success = fg(theme.ok),
            warning = fg(theme.warn),
            danger = fg(theme.error),
            border = fg(theme.border),
            glyphs = if (glyphs == Glyphs.ASCII) TesseraGlyphs.Ascii else TesseraGlyphs.Unicode,
        )
    }

    // Only a modifier the style sets is set here, so a span laid over another keeps what it does not change.
    private fun on(
        s: CoxStyle,
        m: CoxModifier,
    ): Boolean? = if (m in s.modifiers) true else null
}
