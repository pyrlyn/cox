package cox.tui

import cox.protocol.Event
import cox.protocol.Level
import cox.sanitize.sanitize

/**
 * The line pinned above the transcript for the rest of the session: the one piece of chrome that is not a cell. The
 * surface draws it with a badge on its own background, so it stays visible where a terminal drops the text colour.
 */
public data class Banner(
    public val text: String,
) {
    public companion object {
        /** A security notice becomes the banner; every other event is not one. */
        public fun of(event: Event): Banner? =
            (event as? Event.Notice)?.takeIf { it.level == Level.SECURITY }?.let { Banner(sanitize(it.text)) }
    }
}
