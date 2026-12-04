package cox.render

import cox.sanitize.DisplayWidth

/** What rendering needs besides the thing it renders: the one value every render function takes. */
public data class Look(
    /** Columns available. */
    public val width: Int,
    /** How many columns a string takes; the surface that draws knows its terminal's table. */
    public val columns: DisplayWidth,
    /** The highlighting theme, already resolved from `tui.syntax_theme` and `tui.theme`. */
    public val syntax: SyntaxTheme = SyntaxTheme.DARK,
    /** What reads code into highlighted runs; [Highlighter.NONE] prints it plain. */
    public val highlighter: Highlighter = Highlighter.NONE,
    /** What the terminal can print, as [resolveGlyphs] decided. */
    public val glyphs: Glyphs = Glyphs.UNICODE,
    /** `Ctrl+T`: thinking expanded rather than a one-line count. */
    public val showThinking: Boolean = false,
    /** `Ctrl+O`: diffs in full rather than their `+n −m` header. */
    public val showDiffs: Boolean = false,
    /** `tui.diff`: whether a wide viewport splits a diff in two. */
    public val diff: DiffMode = DiffMode.AUTO,
    /** Ticks (100 ms) since start; drives the spinner and elapsed time. */
    public val tick: Long = 0,
    /** `tui.motion = reduced`: nothing on screen moves by itself. */
    public val still: Boolean = false,
    /** Leave sanitize markers where something was removed. */
    public val marks: Boolean = false,
    /** The colour roles every styled span picks from, resolved from `tui.theme` and `NO_COLOR`. */
    public val colors: Theme = Theme.dark(),
    /**
     * `Ctrl+E`: whether this tool cell is the one still in the viewport the key can reach. Null: not this cell, so its
     * fold line points at `/expand <id>`; otherwise whether it is open. Set per cell by the caller.
     */
    public val expandLast: Boolean? = null,
)
