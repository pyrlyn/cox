package cox.tui

import cox.sanitize.DisplayWidth
import tessera.core.displayWidth

/** The columns text takes as tessera measures it, which is how the screen it draws on will lay the text out. */
public val TERMINAL_COLUMNS: DisplayWidth = DisplayWidth { it.displayWidth() }
