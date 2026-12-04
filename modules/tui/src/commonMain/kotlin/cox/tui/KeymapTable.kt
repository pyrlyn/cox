package cox.tui

/**
 * Where a key applies: the composer with no turn, a running turn, a modal that takes the keys (approval, question,
 * picker), or an overlay drawn over the transcript (help, diff).
 */
public enum class KeyContext(
    public val label: String,
) {
    Idle("idle"),
    Running("running"),
    Modal("modal"),
    Overlay("overlay"),
}

/** One default binding: the key as the hints print it, the action id, and where it applies. */
public data class KeymapRow(
    public val key: String,
    public val action: String,
    public val context: KeyContext,
)

/**
 * The one keymap the footer hints, the `?` overlay and `/help` read, and the default [Keymap]. Within a context the
 * first rows are the footer hints, so order matters; an action's rows stay together.
 */
public val KEYMAP: List<KeymapRow> =
    listOf(
        KeymapRow("Enter", "send", KeyContext.Idle),
        KeymapRow("Shift+Tab", "mode.cycle", KeyContext.Idle),
        KeymapRow("@", "file", KeyContext.Idle),
        KeymapRow("/", "command", KeyContext.Idle),
        KeymapRow("?", "help", KeyContext.Idle),
        KeymapRow("Shift+Enter", "newline", KeyContext.Idle),
        KeymapRow("Alt+Enter", "newline", KeyContext.Idle),
        KeymapRow("Ctrl+Enter", "newline", KeyContext.Idle),
        KeymapRow("Ctrl+R", "history", KeyContext.Idle),
        KeymapRow("Ctrl+T", "thinking", KeyContext.Idle),
        KeymapRow("Ctrl+O", "transcript", KeyContext.Idle),
        KeymapRow("Ctrl+E", "expand", KeyContext.Idle),
        KeymapRow("Ctrl+G", "diff", KeyContext.Idle),
        // Push-to-talk; a running turn falls back to this row, so a transcript can queue like Enter.
        KeymapRow("Alt+V", "voice", KeyContext.Idle),
        // A plugin's commands and keys are reachable only after this fires once.
        KeymapRow("Ctrl+K", "plugin.leader", KeyContext.Idle),
        KeymapRow("Ctrl+C", "quit", KeyContext.Idle),
        KeymapRow("Ctrl+D", "quit", KeyContext.Idle),
        // Plain letters, so only an empty composer claims them: typing "yes" still types "yes".
        KeymapRow("y", "copy", KeyContext.Idle),
        KeymapRow("Shift+Y", "copy.all", KeyContext.Idle),
        KeymapRow("Esc", "interrupt", KeyContext.Running),
        KeymapRow("Ctrl+C", "interrupt", KeyContext.Running),
        KeymapRow("Ctrl+B", "background", KeyContext.Running),
        KeymapRow("Ctrl+O", "transcript", KeyContext.Running),
        KeymapRow("Alt+Enter", "send.now", KeyContext.Running),
        KeymapRow("Ctrl+Enter", "send.now", KeyContext.Running),
        KeymapRow("Ctrl+U", "unqueue", KeyContext.Running),
        KeymapRow("Enter", "choose", KeyContext.Modal),
        KeymapRow("Esc", "close", KeyContext.Modal),
        KeymapRow("Up", "previous", KeyContext.Modal),
        KeymapRow("Down", "next", KeyContext.Modal),
        // Only over the theme picker; the hints leave it off other modals.
        KeymapRow("Ctrl+E", "theme.edit", KeyContext.Modal),
        KeymapRow("Esc", "close", KeyContext.Overlay),
        KeymapRow("?", "close", KeyContext.Overlay),
        KeymapRow("PageUp", "scroll.up", KeyContext.Overlay),
        KeymapRow("PageDown", "scroll.down", KeyContext.Overlay),
    )

/** An action id as the footer and the overlay print it: `mode.cycle` is `mode cycle`. */
public fun actionLabel(action: String): String = action.replace('.', ' ')
