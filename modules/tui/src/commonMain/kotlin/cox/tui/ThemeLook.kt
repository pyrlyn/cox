package cox.tui

import cox.render.SyntaxTheme
import cox.render.Theme

/** What the screen was drawn with before `/theme` opened, which `Esc` puts back. */
internal data class ThemeLook(
    val dark: Boolean,
    val theme: Theme,
    val syntax: SyntaxTheme,
)
