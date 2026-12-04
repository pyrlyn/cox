package cox.tui

/**
 * What the terminal in front of us can do. Every terminal feature reads a field here instead of guessing on its own,
 * so the guess is made once. Each field is conservative (`false` for anything not positively recognised), so an
 * unknown terminal loses features instead of breaking.
 */
public data class Caps(
    /** 24-bit colour prints as sent, not as the nearest palette colour. */
    val truecolor: Boolean = false,
    /** The kitty keyboard protocol: press, repeat and release, and keys reported without ambiguity. */
    val kittyKeyboard: Boolean = false,
    /** OSC 8 hyperlinks. */
    val osc8: Boolean = false,
    /** OSC 52 clipboard writes. */
    val osc52: Boolean = false,
    /** OSC 9 desktop notifications. */
    val osc9: Boolean = false,
    /** OSC 9;4 progress on the tab or taskbar. */
    val osc94: Boolean = false,
    /** OSC 22 pointer shapes: the terminal changes the mouse pointer when asked. */
    val osc22: Boolean = false,
    /** Focus-in and focus-out reports (DECSET 1004). */
    val focus: Boolean = false,
    /** An inline image protocol (kitty graphics or iTerm2's own). */
    val images: Boolean = false,
    /** Inside tmux, which forwards some escapes to the outer terminal and swallows others. */
    val insideTmux: Boolean = false,
    /** Over SSH; only reported today. */
    val insideSsh: Boolean = false,
) {
    /**
     * Every field as `(name, value)`, in the order `doctor` prints them. The names are the `[tui.caps]` keys, so a
     * user overrides a field by the name `doctor` shows.
     */
    public fun fields(): List<Pair<String, Boolean>> =
        listOf(
            "truecolor" to truecolor,
            "kitty_keyboard" to kittyKeyboard,
            "osc8" to osc8,
            "osc52" to osc52,
            "osc9" to osc9,
            "osc9_4" to osc94,
            "osc22" to osc22,
            "focus" to focus,
            "images" to images,
            "inside_tmux" to insideTmux,
            "inside_ssh" to insideSsh,
        )

    /**
     * `[tui.caps]`: a named field overrides the detected or queried value. An unknown name is ignored rather than
     * refused, so a typo in the config cannot stop the UI. `inside_tmux` and `inside_ssh` are facts, not switches.
     */
    public fun apply(overrides: Map<String, Boolean>): Caps =
        overrides.entries.fold(this) { caps, (name, on) ->
            when (name) {
                "truecolor" -> caps.copy(truecolor = on)
                "kitty_keyboard" -> caps.copy(kittyKeyboard = on)
                "osc8" -> caps.copy(osc8 = on)
                "osc52" -> caps.copy(osc52 = on)
                "osc9" -> caps.copy(osc9 = on)
                "osc9_4" -> caps.copy(osc94 = on)
                "osc22" -> caps.copy(osc22 = on)
                "focus" -> caps.copy(focus = on)
                "images" -> caps.copy(images = on)
                else -> caps
            }
        }

    public companion object {
        /**
         * The environment's guess; [env] reads a variable, so a test feeds terminal fingerprints without touching the
         * process. Two families: the kitty family (kitty, Ghostty, WezTerm, foot) speaks the kitty keyboard and
         * graphics protocols; the wider modern set adds terminals with their own truecolor and OSC 8, 52 and 9
         * (iTerm2, VS Code, Alacritty, Windows Terminal). Inside tmux the keyboard protocol is off, since tmux does
         * not forward its query reliably, while OSC 8 and 52, which tmux forwards, stay.
         */
        private val truecolorValues = setOf("truecolor", "24bit")

        public fun detect(env: (String) -> String?): Caps {
            val f = Fingerprint(env)
            val colorterm = env("COLORTERM")
            return Caps(
                truecolor = env("NO_COLOR") == null && (f.modern || colorterm in truecolorValues),
                kittyKeyboard = f.kittyFamily && !f.tmux,
                osc8 = f.modern,
                osc52 = f.modern,
                osc9 = f.modern,
                osc94 = f.kittyFamily || f.windowsTerminal,
                osc22 = f.drawsPointer,
                // Focus reports are a near-universal xterm extension; only an unset TERM (no terminal) turns it off.
                focus = f.term.isNotEmpty(),
                images = f.kittyFamily || f.program == "iTerm.app",
                insideTmux = f.tmux,
                insideSsh = env("SSH_TTY") != null,
            )
        }
    }
}

/** What the environment says about the terminal, read once for [Caps.detect]. */
private class Fingerprint(
    env: (String) -> String?,
) {
    val term = env("TERM").orEmpty()
    val program = env("TERM_PROGRAM").orEmpty()
    val tmux = env("TMUX") != null
    val windowsTerminal = env("WT_SESSION") != null
    private val kittyWindow = env("KITTY_WINDOW_ID") != null || term == "xterm-kitty"
    private val foot = term.startsWith("foot")
    val kittyFamily = kittyWindow || foot || program in setOf("ghostty", "WezTerm")
    val modern = kittyFamily || windowsTerminal || term == "alacritty" || program in setOf("iTerm.app", "vscode")

    // Only the terminals known to draw OSC 22; WezTerm and the rest of the modern set ignore it, and tmux swallows it.
    val drawsPointer = !tmux && (kittyWindow || foot || program == "ghostty")
}
