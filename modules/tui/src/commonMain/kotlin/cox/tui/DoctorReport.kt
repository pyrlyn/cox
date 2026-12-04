package cox.tui

/**
 * What `cox doctor` says about the terminal UI, the archive's `check_terminal` and `check_keybindings`: the same
 * capability guess, probe and `[tui]` settings a session would resolve, told without opening one.
 */
public object DoctorReport {
    private const val AUTO = "auto"

    /**
     * The terminal row's details after `TERM` and the colour: the size when a terminal answered, the theme `auto`
     * resolves to, every capability with what decided it (`config` beats `query` beats `env`), and how notifications
     * are written. [queried] and [size] are null without a terminal to ask.
     */
    public fun terminal(
        env: (String) -> String?,
        settings: TuiSettings,
        queried: Queried?,
        size: Pair<Int, Int>?,
    ): List<String> {
        val asked = queried ?: Queried()
        val detected = asked.applyTo(Caps.detect(env))
        val caps = detected.apply(settings.caps)
        val decided =
            setOfNotNull(
                "kitty_keyboard".takeIf { asked.kittyKeyboard != null },
                "osc22".takeIf { asked.osc22 != null },
            )
        val sources =
            caps.fields().zip(detected.fields()).joinToString(", ") { (field, before) ->
                val (name, value) = field
                val source =
                    when {
                        value != before.second -> "config"
                        name in decided -> "query"
                        else -> "env"
                    }
                "$name=$value ($source)"
            }
        val shown = size?.let { (columns, rows) -> "size ${columns}x$rows" }
        val notify = "notify via ${TerminalEscapes.notifyVia(caps, TerminalEscapes.isVte(env))}"
        return listOfNotNull(shown, theme(settings.theme, queried?.dark), sources, notify)
    }

    /** Every keybinding the loader skipped ([notices]) and every key two bindings claim in one context. */
    public fun keybindings(
        loaded: LoadedKeymap,
        notices: List<String>,
    ): List<String> = notices + loaded.keymap.conflicts()

    private fun theme(
        name: String,
        dark: Boolean?,
    ): String =
        when {
            name != AUTO -> "theme: $name"
            dark == null -> "theme: auto → dark (no OSC 11 reply)"
            dark -> "theme: auto → dark (OSC 11 reply)"
            else -> "theme: auto → light (OSC 11 reply)"
        }
}
