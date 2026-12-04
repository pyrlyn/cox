package cox.tui

import cox.protocol.Event
import cox.protocol.Level
import cox.render.Line
import cox.render.Span
import cox.render.Style
import cox.render.Theme
import cox.sanitize.sanitize

/** The line pinned above the transcript for the rest of the session: the one piece of chrome that is not a cell. */
public data class Banner(
    public val text: String,
) {
    /** One red line; the badge has its own background so it stays visible where a terminal drops the text colour. */
    public fun line(theme: Theme): Line =
        Line(
            listOf(
                Span(" ! ", Style.BOLD.copy(fg = Theme.ALERT_FG, bg = theme.error)),
                Span(" $text ", Style.BOLD.fg(theme.error)),
            ),
        )

    public companion object {
        /** A security notice becomes the banner; every other event is not one. */
        public fun of(event: Event): Banner? =
            (event as? Event.Notice)?.takeIf { it.level == Level.SECURITY }?.let { Banner(sanitize(it.text)) }
    }
}
