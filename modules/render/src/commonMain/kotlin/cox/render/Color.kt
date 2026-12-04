package cox.render

/**
 * A colour as a terminal draws it: the terminal's own, one of its sixteen named ANSI colours, a 256-colour index or
 * 24-bit. The names are the terminal's, so a light or dark palette adapts them; only [Rgb] is fixed.
 */
public sealed interface Color {
    /** The terminal's default for wherever the colour is used. */
    public data object Reset : Color

    /** Slot [index] (0-255) of the xterm palette. */
    public data class Indexed(
        public val index: Int,
    ) : Color {
        init {
            require(index in 0..MAX_CHANNEL) { "palette index out of range: $index" }
        }
    }

    /** 24-bit colour; each channel 0-255. */
    public data class Rgb(
        public val r: Int,
        public val g: Int,
        public val b: Int,
    ) : Color {
        init {
            require(r in 0..MAX_CHANNEL && g in 0..MAX_CHANNEL && b in 0..MAX_CHANNEL) { "channel out of range" }
        }
    }
}

/** The sixteen ANSI colours in palette order: the eight hues, then their bright forms. */
public enum class AnsiColor : Color {
    BLACK,
    RED,
    GREEN,
    YELLOW,
    BLUE,
    MAGENTA,
    CYAN,
    GRAY,
    DARK_GRAY,
    LIGHT_RED,
    LIGHT_GREEN,
    LIGHT_YELLOW,
    LIGHT_BLUE,
    LIGHT_MAGENTA,
    LIGHT_CYAN,
    WHITE,
}

/** The largest value of a colour channel or a palette index. */
public const val MAX_CHANNEL: Int = 255
