package cox.tui

import cox.render.Glyphs
import cox.render.Line
import cox.render.Style
import cox.render.Theme
import cox.sanitize.DisplayWidth
import cox.sanitize.sanitize
import cox.sanitize.truncate
import cox.search.rankRows

/** The columns of an earlier session's prompt row in the `Ctrl+R` picker. */
private const val PROMPT_ROW_COLUMNS = 80

/** Rows a picker lists at most: the query narrows the list, it does not scroll. */
private const val MAX_SHOWN = 8

/**
 * One `Ctrl+R` row from another session: its coarse [age] (`2d` reads `2d ago`, `now` stays) and the prompt's first
 * line, cut to 80 columns.
 */
public fun promptEntry(
    age: String,
    text: String,
    columns: DisplayWidth,
): String {
    val ago = if (age.lastOrNull() in setOf('m', 'h', 'd')) "$age ago" else age
    val first = sanitize(text.lineSequence().firstOrNull().orEmpty())
    return "$ago · ${truncate(first, PROMPT_ROW_COLUMNS, "...", columns)}"
}

/** What a picker lists, which decides what its choice does. */
public enum class PickerKind(
    /** What the picker's first row shows before the query. */
    public val prefix: String,
) {
    Files("@"),
    Commands("/"),
    History("history: "),
    Sessions("resume: "),
    Rewind("rewind to: "),
    RewindWhat("restore: "),

    /** `Tab` on a `git` line: a subcommand, a branch or a path. */
    Shell("complete: "),

    /** `/theme`: the theme catalog's names, then `syntax: ` rows; moving the cursor previews the row. */
    Themes("theme: "),

    /** `/plugin new` without `--lang`: the language to scaffold in. */
    PluginLang("lang: "),
}

/** What a key did to a [Picker]. */
public sealed interface Pick {
    /** The picker stays open. */
    public data object Open : Pick

    /** `Esc`, or `Backspace` on an empty query. */
    public data object Closed : Pick

    /** `Enter` or `Tab` on [row]. */
    public data class Chosen(
        public val row: String,
    ) : Pick
}

/**
 * One list behind `@` files, `/` commands, `Ctrl+R` history, sessions, `git` completion and themes, filtered by what
 * is typed after the key that opened it. A query ranks the rows as the archive's nucleo did, through the fuzzy scorer
 * `glob` uses, so the user and the model find a file the same way; without one the rows keep the order given.
 */
public class Picker(
    public val kind: PickerKind,
    private val items: List<String>,
) {
    public var query: String = ""
        private set
    public var selected: Int = 0
        private set

    /** The rows matching [query], best first, at most eight. */
    public var matches: List<String> = refiltered()
        private set

    /** This picker with [text] already typed: the last word of a shell line, or the token `Tab` took. */
    public fun withQuery(text: String): Picker = also { type(text) }

    public fun key(key: Key): Pick {
        val typed = key.char?.takeIf { !key.ctrl }
        return when {
            typed != null -> type(query + typed)

            key.code == KeyCode.Named.Esc -> Pick.Closed

            // Backspace past the start of the query is "never mind".
            key.code == KeyCode.Named.Backspace -> if (query.isEmpty()) Pick.Closed else type(query.dropLast(1))

            key.code in CHOOSERS -> matches.getOrNull(selected)?.let { Pick.Chosen(it) } ?: Pick.Closed

            else -> move(key.code)
        }
    }

    /** The query row in bold, then one row per match, the selected one marked and in the selection colour. */
    public fun lines(
        glyphs: Glyphs,
        theme: Theme,
    ): List<Line> {
        val rows =
            matches.mapIndexed { i, row ->
                if (i == selected) {
                    Line.styled(" ${glyphs.cursor} ${sanitize(row)}", Style(fg = theme.selection))
                } else {
                    Line.raw("   ${sanitize(row)}")
                }
            }
        return listOf(Line.styled(" ${kind.prefix}${sanitize(query)}", Style.BOLD)) + rows
    }

    private fun type(text: String): Pick {
        query = text
        matches = refiltered()
        selected = 0
        return Pick.Open
    }

    private fun refiltered(): List<String> = (if (query.isEmpty()) items else rankRows(items, query)).take(MAX_SHOWN)

    private fun move(code: KeyCode): Pick {
        when (code) {
            KeyCode.Named.Up -> {
                selected = (selected - 1).coerceAtLeast(0)
            }

            KeyCode.Named.Down -> {
                if (selected + 1 < matches.size) selected += 1
            }

            else -> {}
        }
        return Pick.Open
    }

    private companion object {
        val CHOOSERS = setOf(KeyCode.Named.Enter, KeyCode.Named.Tab)
    }
}
