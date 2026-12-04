package cox.render

/**
 * What a drawn run links to. A link is always derived from text the user can read on screen ([Shown]) or declared by
 * a plugin ([To]); model text never carries one. The surface turns a link into OSC 8 or a click target only after
 * [linkTarget] confines it.
 */
public sealed interface Link {
    /** The drawn text itself is the target: a URL, or a workspace path with an optional `:line`. */
    public data object Shown : Link

    /** A plugin's declared target, which the drawn text need not show; [resolveLink] checks its form again. */
    public data class To(
        public val target: String,
    ) : Link
}

/** A run of text with one style. */
public data class Span(
    public val text: String,
    public val style: Style = Style.PLAIN,
    public val link: Link? = null,
) {
    public companion object {
        /** [text] in the given [style]. */
        public fun styled(
            text: String,
            style: Style,
        ): Span = Span(text, style)
    }
}

/** One row of spans; [style] lies under every span, as a whole line's colour does. */
public data class Line(
    public val spans: List<Span>,
    public val style: Style = Style.PLAIN,
) {
    /** The row's text, every span's in order. */
    public val text: String get() = spans.joinToString("") { it.text }

    public companion object {
        /** [text] as one plain span. */
        public fun raw(text: String): Line = Line(listOf(Span(text)))

        /** [text] as one span on a line drawn in [style]. */
        public fun styled(
            text: String,
            style: Style,
        ): Line = Line(listOf(Span(text)), style)

        /** A row with nothing on it. */
        public val EMPTY: Line = Line(emptyList())
    }
}
