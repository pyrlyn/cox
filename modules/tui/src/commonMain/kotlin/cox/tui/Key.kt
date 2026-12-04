package cox.tui

/**
 * A key as the common code sees it. The terminal layer turns tessera's key events into these, so the keymap, the
 * composer and vim are tested on the JVM without a terminal.
 */
public sealed interface KeyCode {
    /** A printable character, one grapheme. */
    public data class Char(
        public val char: String,
    ) : KeyCode

    /** A function key, `F1` to `F12`. */
    public data class F(
        public val number: Int,
    ) : KeyCode

    /** The keys that are not characters. `BackTab` is what most terminals send for `Shift+Tab`. */
    public enum class Named : KeyCode {
        Enter,
        Esc,
        Tab,
        BackTab,
        Backspace,
        Delete,
        Insert,
        Up,
        Down,
        Left,
        Right,
        Home,
        End,
        PageUp,
        PageDown,
    }
}

/** A modifier held with a key. */
public enum class Modifier {
    Ctrl,
    Alt,
    Shift,
    Super,
}

/** A key and the modifiers held with it. */
public data class Key(
    public val code: KeyCode,
    public val modifiers: Set<Modifier> = emptySet(),
) {
    public val ctrl: Boolean get() = Modifier.Ctrl in modifiers
    public val alt: Boolean get() = Modifier.Alt in modifiers
    public val shift: Boolean get() = Modifier.Shift in modifiers

    /** The character of a [KeyCode.Char], or `null`. */
    public val char: String? get() = (code as? KeyCode.Char)?.char

    public companion object {
        /** A character key: `Key.char("r", Modifier.Ctrl)`. */
        public fun char(
            c: String,
            vararg modifiers: Modifier,
        ): Key = Key(KeyCode.Char(c), modifiers.toSet())

        /** A named key: `Key.of(KeyCode.Named.Enter, Modifier.Shift)`. */
        public fun of(
            code: KeyCode.Named,
            vararg modifiers: Modifier,
        ): Key = Key(code, modifiers.toSet())
    }
}
