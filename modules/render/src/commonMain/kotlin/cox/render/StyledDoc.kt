package cox.render

/**
 * A colour role a styled run takes: a [Theme] role without the permission-mode tints, which are a trust signal
 * nothing but the composer may show. The plugin contract (K7) names the same roles.
 */
public enum class StyleToken {
    TEXT,
    DIM,
    ACCENT,
    USER,
    AGENT,
    TOOL,
    OK,
    WARN,
    ERROR,
    DIFF_ADD,
    DIFF_DEL,
    DIFF_HUNK,
    BORDER,
    SELECTION,
}

/** A run of text with one style, before any surface draws it. */
public data class StyledSpan(
    public val text: String,
    /** Its colour role. */
    public val token: StyleToken = StyleToken.TEXT,
    /** The highlighting colour of code, which wins over [token]. */
    public val rgb: Color.Rgb? = null,
    /** The same run's colour under the light syntax theme, where a surface picks by appearance; [rgb] is then dark. */
    public val light: Color.Rgb? = null,
    public val bold: Boolean = false,
    public val italic: Boolean = false,
    public val strike: Boolean = false,
    public val underline: Boolean = false,
    /** An `http(s)` target, set only on a run whose drawn text is the URL, so a link never hides where it goes. */
    public val link: String? = null,
)

/** One row of runs. */
public typealias StyledLine = List<StyledSpan>

/** What a [Block.Text] started as: a hint for a surface's spacing and font. */
public sealed interface TextKind {
    public data object Paragraph : TextKind

    /** A heading of [level] 1 to 6. */
    public data class Heading(
        public val level: Int,
    ) : TextKind

    public data object List : TextKind

    public data object Quote : TextKind
}

/**
 * One line of a [Block.Text]: its runs and where it sits. A terminal prints the quote bars and the marker before the
 * runs; a GUI draws a bar per quote and hangs the marker in a gutter.
 */
public data class TextLine(
    /** How many quotes the line sits in: one bar each. */
    public val quote: Int = 0,
    /** How deep in nested lists the line is; 0 for a top-level item and outside any list. */
    public val depth: Int = 0,
    /** A list item's bullet or number (`3.`) on the item's first line; empty on any other line. */
    public val marker: String = "",
    public val spans: StyledLine = emptyList(),
)

/** A top-level block of a [StyledDoc]. */
public sealed interface Block {
    /**
     * Prose; a heading's `#` run, an item's marker and a quote's bars are not in the text but in [kind] and
     * [lines].
     */
    public data class Text(
        public val kind: TextKind,
        public val lines: kotlin.collections.List<TextLine>,
    ) : Block

    /** A fenced or indented block, highlighted line by line. */
    public data class Code(
        public val lang: String,
        public val lines: kotlin.collections.List<StyledLine>,
    ) : Block

    /** Plain cell text, header row first; each surface lays out the columns. */
    public data class Table(
        public val rows: kotlin.collections.List<kotlin.collections.List<String>>,
    ) : Block

    /** A thematic break. */
    public data object Rule : Block
}

/**
 * Markdown as blocks of runs tagged with roles, never a terminal style. A terminal puts a blank line between
 * blocks.
 */
public data class StyledDoc(
    public val blocks: List<Block>,
) {
    /** Every block as Markdown, a blank line between them: the one writer copying a streamed reply goes through. */
    public fun markdown(): String = blocks.mapNotNull(::markdownOf).joinToString("\n\n")
}
