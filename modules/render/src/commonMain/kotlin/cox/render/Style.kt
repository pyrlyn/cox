package cox.render

/** A text attribute a terminal draws beside the colours. */
public enum class Modifier {
    BOLD,
    DIM,
    ITALIC,
    UNDERLINED,
    CROSSED_OUT,
    REVERSED,
}

/** How a run of text is drawn. A null colour leaves whatever is underneath, which [patch] relies on. */
public data class Style(
    public val fg: Color? = null,
    public val bg: Color? = null,
    public val modifiers: Set<Modifier> = emptySet(),
) {
    /** This style with [other] on top: its colours where it sets them, and both sets of modifiers. */
    public fun patch(other: Style): Style = Style(other.fg ?: fg, other.bg ?: bg, modifiers + other.modifiers)

    /** This style with the foreground [color]. */
    public fun fg(color: Color): Style = copy(fg = color)

    /** This style with [modifier] added. */
    public fun with(modifier: Modifier): Style = copy(modifiers = modifiers + modifier)

    public companion object {
        /** No colour and no modifier: the terminal's own text. */
        public val PLAIN: Style = Style()

        /** Bold only. */
        public val BOLD: Style = Style(modifiers = setOf(Modifier.BOLD))

        /** Dim only. */
        public val DIM: Style = Style(modifiers = setOf(Modifier.DIM))
    }
}
