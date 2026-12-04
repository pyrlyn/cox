package cox.tui

/** What a key did in the [Composer] beyond editing text. */
public sealed interface ComposerEdit {
    public data object Nothing : ComposerEdit

    /** Enter: the text to send; the composer is empty again. */
    public data class Submit(
        val text: String,
    ) : ComposerEdit

    /**
     * `Ctrl+Enter` or `Alt+Enter` while a turn runs: the text, already cleared like [Submit]'s, for the caller to
     * fold into the interrupt-then-send that send-now means.
     */
    public data class SendNow(
        val text: String,
    ) : ComposerEdit

    public data object OpenFiles : ComposerEdit

    public data object OpenCommands : ComposerEdit

    public data object OpenHistory : ComposerEdit
}

/** A token before the cursor the pickers complete: `@` and the word after it, or `/` and the command typed so far. */
public data class ComposerToken(
    val sigil: Char,
    val query: String,
)

/**
 * The composer: a [TextArea] whose keys that mean something to cox (send, newline, `@`, `/`, history) are decided
 * here, and everything else is plain editing. Pure, like the rest of the UI state; the pickers those keys open are
 * the state's.
 */
public class Composer {
    private var area = TextArea()
    private val sent = mutableListOf<String>()

    // The history entry on screen while browsing with Up and Down.
    private var browsing: Int? = null
    private var vim: Vim? = null

    /** The vim mode, or `null` when vim keys are off. */
    public val vimMode: VimMode? get() = vim?.mode

    public val text: String get() = area.lines.joinToString("\n")

    public val isEmpty: Boolean get() = area.lines.all { it.isBlank() }

    public val lineCount: Int get() = area.lines.size

    /** The cursor inside the text. */
    public val cursor: Pos get() = area.cursor

    /** The text area, for the view. */
    public val textArea: TextArea get() = area

    /** Submitted texts, oldest first. */
    public val history: List<String> get() = sent

    /** `tui.vim`: normal and insert modes over the same text. */
    public fun setVim(on: Boolean) {
        vim = if (on) Vim() else null
    }

    public fun setText(text: String) {
        area = TextArea()
        area.insertStr(text)
    }

    /** Inserts at the cursor: a paste, or what a picker chose. */
    public fun insert(text: String) {
        area.insertStr(text)
    }

    /**
     * Tab on an `@word` (anywhere) or a `/word` (the whole first line so far) just before the cursor: removes `word`
     * and returns the sigil and the word, leaving the sigil for the picker's choice to follow, exactly as when the
     * picker was opened by typing it.
     */
    public fun takeToken(): ComposerToken? {
        val (row, col) = area.cursor
        val before = TextLines.codePoints(area.lines[row]).take(col).joinToString("")
        val word = before.takeLastWhile { !it.isWhitespace() }
        val wholeLine = row == 0 && word.length == before.length
        val sigil = word.firstOrNull()?.takeIf { it == '@' || (it == '/' && wholeLine) } ?: return null
        val query = word.substring(1)
        repeat(TextLines.columnCount(query)) { area.deleteChar() }
        return ComposerToken(sigil, query)
    }

    /** [busy]: whether a turn runs, which changes what `Ctrl+Enter` and `Alt+Enter` mean. */
    public fun key(
        key: Key,
        busy: Boolean,
    ): ComposerEdit =
        when {
            vim?.key(key, area) == true -> ComposerEdit.Nothing
            key.code == KeyCode.Named.Enter -> enter(key, busy)
            else -> other(key)
        }

    // Shift+Enter always stays a newline, busy or not, since it is never send-now's trigger.
    private fun enter(
        key: Key,
        busy: Boolean,
    ): ComposerEdit {
        val text = text
        return when {
            busy && (key.ctrl || key.alt) -> {
                ComposerEdit.SendNow(text).also { area = TextArea() }
            }

            key.shift || key.alt || key.ctrl -> {
                ComposerEdit.Nothing.also { area.insertNewline() }
            }

            isEmpty -> {
                ComposerEdit.Nothing
            }

            else -> {
                sent += text
                browsing = null
                area = TextArea()
                ComposerEdit.Submit(text)
            }
        }
    }

    private fun other(key: Key): ComposerEdit {
        val (row, col) = area.cursor
        val typed = key.char?.takeIf { !key.ctrl }
        return when {
            key.ctrl && key.char == "r" -> ComposerEdit.OpenHistory

            typed == "@" -> ComposerEdit.OpenFiles.also { area.insertChar("@") }

            typed == "/" && row == 0 && col == 0 && isEmpty -> ComposerEdit.OpenCommands.also { area.insertChar("/") }

            // Tab completes an `@` or `/` token (the state's) and never types a tab into the prompt.
            key.code == KeyCode.Named.Tab -> ComposerEdit.Nothing

            browseHistory(key.code, row) -> ComposerEdit.Nothing

            else -> ComposerEdit.Nothing.also { area.input(key) }
        }
    }

    /** Up on the first line steps back through what was sent, Down on the last line forward again. */
    private fun browseHistory(
        code: KeyCode,
        row: Int,
    ): Boolean {
        val back = code == KeyCode.Named.Up && row == 0 && sent.isNotEmpty()
        val forward = code == KeyCode.Named.Down && browsing != null && row + 1 == lineCount
        when {
            back -> browse(browsing?.let { (it - 1).coerceAtLeast(0) } ?: sent.lastIndex)
            forward -> browse(browsing?.let { it + 1 }?.takeIf { it < sent.size })
        }
        return back || forward
    }

    private fun browse(index: Int?) {
        browsing = index
        setText(index?.let { sent.getOrNull(it) }.orEmpty())
    }
}
