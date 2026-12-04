package cox.tui

import cox.render.Color
import cox.render.Glyphs
import cox.render.Line
import cox.render.Span
import cox.render.Style
import cox.render.Theme
import cox.render.ThemeFile
import cox.render.ThemeToken
import cox.render.formatColor
import cox.render.parseColor
import cox.sanitize.sanitize

/** Token rows drawn at once; the rest scroll, as a picker's list does. */
private const val VISIBLE = 10

/** Longer than any colour spelling [parseColor] reads (`lightmagenta`). */
private const val MAX_INPUT = 16

/** The width of the token column, past the longest token name. */
private const val TOKEN_COLUMNS = 12

/** The title row and the key row around the token rows. */
private const val FRAME_ROWS = 2

private val TOKENS = ThemeToken.entries

/** What a key asked of the caller. */
public enum class EditorOutcome {
    /** `Enter` or `Ctrl+S` with a valid input: write the edits out. */
    Save,

    /** `Esc`: drop every edit and draw what was drawn before. */
    Revert,
}

/**
 * The theme editor: the 17 colour tokens of one theme with a swatch and the current value, the selected one edited
 * in place. Every keystroke that parses is applied to the file's overrides at once, so the caller redraws with
 * [theme] as a live preview; one that does not parse is flagged and leaves the old colour in place.
 */
public class ThemeEditor(
    /** The theme's catalog name. */
    public val name: String,
    /** A built-in cannot be written in place; the save picks a `-custom` name. */
    public val builtin: Boolean,
    /** Which half of `[tokens]` is edited and previewed. */
    public val dark: Boolean,
    file: ThemeFile,
) {
    public var file: ThemeFile = file
        private set

    /** Index into [ThemeToken.entries]. */
    public var selected: Int = 0
        private set

    /** The first token row on screen. */
    private var top = 0
    public var input: String = ""
        private set
    public var invalid: Boolean = false
        private set
    private val accepted = LinkedHashMap<ThemeToken, Color>()

    /** Every accepted change, one per token in the order first edited, the last value winning. */
    public val edits: List<Pair<ThemeToken, Color>> get() = accepted.toList()

    init {
        moveTo(0)
    }

    /** The preview: what the file draws with every accepted edit applied. */
    public fun theme(): Theme = file.theme(dark)

    public fun key(key: Key): EditorOutcome? =
        when {
            key.code == KeyCode.Named.Esc -> EditorOutcome.Revert
            key.code == KeyCode.Named.Enter || (key.ctrl && key.char == "s") -> save()
            else -> null.also { moveOrType(key) }
        }

    private fun moveOrType(key: Key) {
        val typed = key.char?.takeIf { !key.ctrl && !key.alt && it.length == 1 && it[0] in '!'..'~' }
        when {
            key.code == KeyCode.Named.Up || key.code == KeyCode.Named.BackTab || isBackTab(key) -> moveTo(previous())
            key.code == KeyCode.Named.Down || key.code == KeyCode.Named.Tab -> moveTo((selected + 1) % TOKENS.size)
            key.code == KeyCode.Named.Backspace -> edit(input.dropLast(1))
            typed != null && input.length < MAX_INPUT -> edit(input + typed)
        }
    }

    public fun height(): Int = FRAME_ROWS + minOf(VISIBLE, TOKENS.size)

    public fun lines(
        g: Glyphs,
        theme: Theme,
    ): List<Line> {
        // The ASCII set swaps the box-drawing rule for `-`; the swatch follows, since a terminal that cannot draw `─`
        // cannot draw `█` either.
        val ascii = g.rule.all { it.code < ASCII_END }
        val variant = if (dark) "dark" else "light"
        val colors = theme().colors()
        val rows =
            (top until minOf(top + VISIBLE, TOKENS.size)).map { i ->
                val mine = i == selected
                val spans =
                    mutableListOf(
                        Span(" ${if (mine) g.cursor else " "} ${TOKENS[i].key.padEnd(TOKEN_COLUMNS)}"),
                        Span(if (ascii) "##" else "██", Style(fg = colors[i])),
                    )
                if (mine) {
                    spans += Span(" $input${g.caret}", Style(fg = theme.selection))
                    if (invalid) spans += Span("  invalid colour", Style(fg = theme.error))
                } else {
                    spans += Span(" ${formatColor(colors[i])}")
                }
                Line(spans)
            }
        val arrows = if (ascii) "Up/Down" else "↑↓"
        val sep = g.sep
        return listOf(Line.styled(" theme ${sanitize(name)} $sep $variant", Style.BOLD)) + rows +
            Line.styled(" $arrows move $sep Enter save $sep Esc revert", Style(fg = theme.dim))
    }

    private fun save(): EditorOutcome? = if (invalid) null else EditorOutcome.Save

    private fun previous(): Int = (selected + TOKENS.size - 1) % TOKENS.size

    // tessera sends `Shift+Tab` as `Tab` with Shift, which the keymap takes as `BackTab`.
    private fun isBackTab(key: Key): Boolean = key.code == KeyCode.Named.Tab && key.shift

    /** Moves the cursor, dropping an input that did not parse for the value in use. */
    private fun moveTo(index: Int) {
        selected = index
        if (index < top) {
            top = index
        } else if (index >= top + VISIBLE) {
            top = index + 1 - VISIBLE
        }
        input = formatColor(theme().colors()[index])
        invalid = false
    }

    private fun edit(text: String) {
        input = text
        val color = parseColor(input)
        invalid = color == null
        if (color == null) return
        val token = TOKENS[selected]
        val f = file
        file = if (dark) f.copy(dark = f.dark + (token to color)) else f.copy(light = f.light + (token to color))
        accepted[token] = color
    }

    private companion object {
        const val ASCII_END = 128
    }
}
