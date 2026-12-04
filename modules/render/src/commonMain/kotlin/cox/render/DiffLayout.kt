package cox.render

/** Below this many columns a pane is too narrow to read a line of code, so a diff stays stacked. */
public const val SIDE_MIN_WIDTH: Int = 120

/** Two columns of indent, as stacked lines have, and one `│` between the panes. */
private const val SIDE_CHROME = 3

private const val PANES = 2

/** `tui.diff`: whether a wide viewport may split a diff into two panes. */
public enum class DiffMode {
    /** Side by side from [SIDE_MIN_WIDTH] columns, stacked below. */
    AUTO,

    /** The same threshold as [AUTO]; named so a config can say what it wants. */
    SIDE,

    /** Never split. */
    STACKED,
    ;

    public companion object {
        /** `tui.diff`'s value; an unknown one is [AUTO]: a typo costs a layout choice, not a start. */
        public fun parse(value: String): DiffMode =
            when (value) {
                "side" -> SIDE
                "stacked" -> STACKED
                else -> AUTO
            }
    }
}

/** How the hunks are laid out. */
public sealed interface DiffLayout {
    public data object Stacked : DiffLayout

    /** Two panes of [left] and [right] columns. */
    public data class Side(
        public val left: Int,
        public val right: Int,
    ) : DiffLayout

    public companion object {
        /** The layout [mode] takes at [width] columns. */
        public fun pick(
            mode: DiffMode,
            width: Int,
        ): DiffLayout {
            if (mode == DiffMode.STACKED || width < SIDE_MIN_WIDTH) return Stacked
            val usable = width - SIDE_CHROME
            val left = usable / PANES
            return Side(left, usable - left)
        }
    }
}
