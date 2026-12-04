package cox.tui

/**
 * The [KEYMAP] actions the UI dispatches; each [id] is the table's action column and a `keybindings.toml` key. `@`,
 * `/`, `Ctrl+R` and the modal rows stay with the composer and the modals.
 */
public enum class KeyAction(
    public val id: String,
    private val claude: String? = null,
) {
    Send("send", "chat:submit"),
    Newline("newline", "chat:newline"),
    SendNow("send.now", "chat:sendNow"),
    Interrupt("interrupt", "chat:cancel"),
    ModeCycle("mode.cycle", "chat:cycleMode"),
    Transcript("transcript", "app:toggleTranscript"),
    Help("help"),
    Thinking("thinking"),
    Expand("expand"),
    Diff("diff"),

    /** Arms the next key as `<leader> <key>` for a plugin. */
    PluginLeader("plugin.leader"),
    Background("background", "task:background"),
    Unqueue("unqueue"),
    Quit("quit", "app:exit"),

    /** `y`: the last transcript cell still held, as plain text. */
    Copy("copy"),

    /** `Shift+Y`: the whole transcript still held. */
    CopyAll("copy.all"),

    /** Push-to-talk. */
    Voice("voice"),
    ;

    /** The contexts the action's default rows are in; a rebinding keeps them. */
    public val contexts: List<KeyContext>
        get() = KeyContext.entries.filter { context -> KEYMAP.any { it.action == id && it.context == context } }

    public companion object {
        public fun fromId(id: String): KeyAction? = entries.firstOrNull { it.id == id }

        /** Claude Code's name for the same action; Claude has none that opens a help overlay. */
        public fun fromClaude(name: String): KeyAction? = entries.firstOrNull { it.claude == name }
    }
}
