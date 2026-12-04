package cox.render

import cox.protocol.PermissionMode

/** One semantic colour role; [key] is its name under `[tokens]` in a theme file. */
public enum class ThemeToken(
    public val key: String,
) {
    TEXT("text"),
    DIM("dim"),
    ACCENT("accent"),
    USER("user"),
    AGENT("agent"),
    TOOL("tool"),
    OK("ok"),
    WARN("warn"),
    ERROR("error"),
    DIFF_ADD("diff_add"),
    DIFF_DEL("diff_del"),
    DIFF_HUNK("diff_hunk"),
    BORDER("border"),
    SELECTION("selection"),
    MODE_PLAN("mode_plan"),
    MODE_AUTO("mode_auto"),
    MODE_BYPASS("mode_bypass"),
    ;

    public companion object {
        /** The token a theme file names [key], or null for a name no theme knows. */
        public fun of(key: String): ThemeToken? = entries.firstOrNull { it.key == key }
    }
}

/**
 * Every colour the UI draws, by role. A render site reads a role here instead of naming a colour, so a theme is one
 * place to change and `NO_COLOR` ([mono]) one place to blank.
 */
public data class Theme(
    private val colors: Map<ThemeToken, Color>,
) {
    /** The colour of [token]. */
    public operator fun get(token: ThemeToken): Color = colors[token] ?: Color.Reset

    public val text: Color get() = this[ThemeToken.TEXT]
    public val dim: Color get() = this[ThemeToken.DIM]
    public val accent: Color get() = this[ThemeToken.ACCENT]
    public val user: Color get() = this[ThemeToken.USER]
    public val agent: Color get() = this[ThemeToken.AGENT]
    public val tool: Color get() = this[ThemeToken.TOOL]
    public val ok: Color get() = this[ThemeToken.OK]
    public val warn: Color get() = this[ThemeToken.WARN]
    public val error: Color get() = this[ThemeToken.ERROR]
    public val diffAdd: Color get() = this[ThemeToken.DIFF_ADD]
    public val diffDel: Color get() = this[ThemeToken.DIFF_DEL]
    public val diffHunk: Color get() = this[ThemeToken.DIFF_HUNK]
    public val border: Color get() = this[ThemeToken.BORDER]
    public val selection: Color get() = this[ThemeToken.SELECTION]
    public val modePlan: Color get() = this[ThemeToken.MODE_PLAN]
    public val modeAuto: Color get() = this[ThemeToken.MODE_AUTO]
    public val modeBypass: Color get() = this[ThemeToken.MODE_BYPASS]

    /** Every token's colour, in [ThemeToken] order. */
    public fun colors(): List<Color> = ThemeToken.entries.map { this[it] }

    /** This theme with [overrides] on top; a token they leave out keeps its colour. */
    public fun with(overrides: Map<ThemeToken, Color>): Theme = Theme(colors + overrides)

    /**
     * The tint of the composer prompt in [mode]; the default mode is plain text, so only a mode that changes what
     * runs stands out.
     */
    public fun mode(mode: PermissionMode): Color =
        when (mode) {
            PermissionMode.DEFAULT -> text
            PermissionMode.PLAN -> modePlan
            PermissionMode.AUTO -> modeAuto
            PermissionMode.BYPASS -> modeBypass
        }

    public companion object {
        /**
         * The banner's alert badge is black on [error]'s red in every theme: a fixed contrast choice, not a role, so
         * the badge stays legible whatever a theme picks for the rest.
         */
        public val ALERT_FG: Color = AnsiColor.BLACK

        /** ANSI-16 defaults for a dark background, so the UI works over plain SSH without truecolor. */
        public fun dark(): Theme = Theme(DARK)

        /**
         * The same roles over a light background: only the greys move. The hues are the terminal's own ANSI colours,
         * which a terminal already adapts to its light palette.
         */
        public fun light(): Theme =
            Theme(DARK + mapOf(ThemeToken.DIM to AnsiColor.GRAY, ThemeToken.BORDER to AnsiColor.GRAY))

        /** `NO_COLOR`: every token is the terminal's own colour, so bold and dim are the only hierarchy left. */
        public fun mono(): Theme = Theme(ThemeToken.entries.associateWith { Color.Reset })

        private val DARK: Map<ThemeToken, Color> =
            mapOf(
                ThemeToken.TEXT to Color.Reset,
                ThemeToken.DIM to AnsiColor.DARK_GRAY,
                ThemeToken.ACCENT to AnsiColor.MAGENTA,
                ThemeToken.USER to AnsiColor.BLUE,
                ThemeToken.AGENT to AnsiColor.GREEN,
                ThemeToken.TOOL to AnsiColor.CYAN,
                ThemeToken.OK to AnsiColor.GREEN,
                ThemeToken.WARN to AnsiColor.YELLOW,
                ThemeToken.ERROR to AnsiColor.RED,
                ThemeToken.DIFF_ADD to AnsiColor.GREEN,
                ThemeToken.DIFF_DEL to AnsiColor.RED,
                ThemeToken.DIFF_HUNK to AnsiColor.CYAN,
                ThemeToken.BORDER to AnsiColor.DARK_GRAY,
                ThemeToken.SELECTION to AnsiColor.CYAN,
                ThemeToken.MODE_PLAN to AnsiColor.BLUE,
                ThemeToken.MODE_AUTO to AnsiColor.GREEN,
                ThemeToken.MODE_BYPASS to AnsiColor.RED,
            )
    }
}
