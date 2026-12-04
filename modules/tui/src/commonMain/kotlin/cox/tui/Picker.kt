package cox.tui

import cox.sanitize.DisplayWidth
import cox.sanitize.sanitize
import cox.sanitize.truncate

/** The columns of an earlier session's prompt row in the `Ctrl+R` picker. */
private const val PROMPT_ROW_COLUMNS = 80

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
}

/** What a key did to a [Picker]. */
public sealed interface Pick {
    /** The picker stays open. */
    public data object Open : Pick

    /** `Esc`, or `Backspace` on an empty query. */
    public data object Closed : Pick

    /** `Enter` on [row]. */
    public data class Chosen(
        public val row: String,
    ) : Pick
}

/**
 * A list filtered by what is typed after the key that opened it. K6c filters by substring; the picker slice brings
 * the archive's ranking and its drawing.
 */
public class Picker(
    public val kind: PickerKind,
    private val items: List<String>,
) {
    public var query: String = ""
        private set
    public var selected: Int = 0
        private set

    /** The rows matching [query], in the order given. */
    public val matches: List<String> get() = items.filter { it.contains(query, ignoreCase = true) }

    /** This picker with [text] already typed. */
    public fun withQuery(text: String): Picker = also { query = text }

    private val choosers = setOf(KeyCode.Named.Enter, KeyCode.Named.Tab)

    public fun key(key: Key): Pick {
        val typed = key.char?.takeIf { !key.ctrl && !key.alt }
        return when {
            typed != null -> type(query + typed)
            key.code == KeyCode.Named.Esc -> Pick.Closed
            key.code == KeyCode.Named.Backspace -> if (query.isEmpty()) Pick.Closed else type(query.dropLast(1))
            key.code in choosers -> matches.getOrNull(selected)?.let { Pick.Chosen(it) } ?: Pick.Closed
            else -> move(key.code)
        }
    }

    private fun type(text: String): Pick {
        query = text
        selected = 0
        return Pick.Open
    }

    private fun move(code: KeyCode): Pick {
        when (code) {
            KeyCode.Named.Up -> {
                selected = (selected - 1).coerceAtLeast(0)
            }

            KeyCode.Named.Down -> {
                selected = (selected + 1).coerceAtMost((matches.size - 1).coerceAtLeast(0))
            }

            else -> {}
        }
        return Pick.Open
    }
}
