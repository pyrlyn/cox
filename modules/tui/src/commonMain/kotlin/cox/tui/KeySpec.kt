package cox.tui

private const val F_KEYS = 12

private val modifierNames: Map<String, Modifier> =
    mapOf(
        "ctrl" to Modifier.Ctrl,
        "control" to Modifier.Ctrl,
        "alt" to Modifier.Alt,
        "opt" to Modifier.Alt,
        "option" to Modifier.Alt,
        "meta" to Modifier.Alt,
        "shift" to Modifier.Shift,
        "cmd" to Modifier.Super,
        "command" to Modifier.Super,
        "super" to Modifier.Super,
    )

private val keyNames: Map<String, KeyCode> =
    mapOf(
        "enter" to KeyCode.Named.Enter,
        "return" to KeyCode.Named.Enter,
        "esc" to KeyCode.Named.Esc,
        "escape" to KeyCode.Named.Esc,
        "tab" to KeyCode.Named.Tab,
        "space" to KeyCode.Char(" "),
        "backspace" to KeyCode.Named.Backspace,
        "delete" to KeyCode.Named.Delete,
        "del" to KeyCode.Named.Delete,
        "up" to KeyCode.Named.Up,
        "down" to KeyCode.Named.Down,
        "left" to KeyCode.Named.Left,
        "right" to KeyCode.Named.Right,
        "pageup" to KeyCode.Named.PageUp,
        "pagedown" to KeyCode.Named.PageDown,
        "home" to KeyCode.Named.Home,
        "end" to KeyCode.Named.End,
    )

/** Every key the keymap compares goes through here first. */
public object KeySpec {
    /**
     * Terminals disagree on how a shifted key arrives: `Shift+Tab` is `BackTab`, `?` may or may not carry Shift. So
     * both sides of a comparison are normalized: `BackTab` becomes `Shift+Tab`, and a character drops Shift, since
     * the character itself already says it (`Y`, `?`).
     */
    public fun normalize(key: Key): Key =
        when (key.code) {
            KeyCode.Named.BackTab -> Key(KeyCode.Named.Tab, key.modifiers + Modifier.Shift)
            is KeyCode.Char -> Key(key.code, key.modifiers - Modifier.Shift)
            else -> key
        }

    /**
     * `"ctrl+enter"`, `"shift+tab"`, `"alt+m"`, `"?"`: modifiers, then one key, in any case. `null` for anything
     * else, chords (`ctrl+x ctrl+s`) and unknown modifiers included.
     */
    public fun parse(text: String): Key? {
        val lower = text.trim().lowercase()
        val split = lower.lastIndexOf('+')
        val names = if (split < 0) emptyList() else lower.substring(0, split).split('+').filter { it.isNotEmpty() }
        val modifiers = names.map { modifierNames[it] }
        if (null in modifiers) return null
        val held = modifiers.filterNotNull().toSet()
        return code(lower.substring(split + 1), Modifier.Shift in held)?.let { normalize(Key(it, held)) }
    }

    private fun code(
        name: String,
        shift: Boolean,
    ): KeyCode? =
        keyNames[name] ?: when {
            name.length == 1 && name.single().isWhitespace() -> {
                null
            }

            name.length == 1 -> {
                KeyCode.Char(if (shift) name.uppercase() else name)
            }

            else -> {
                name.removePrefix("f").toIntOrNull()?.takeIf { name.startsWith('f') && it in 1..F_KEYS }?.let {
                    KeyCode.F(it)
                }
            }
        }

    /** `ctrl+enter` as the keymap spells keys: `Ctrl+Enter`. A one-letter key is capitalized after a modifier. */
    public fun shown(text: String): String {
        val parts = text.trim().split('+')
        val last = parts.lastIndex
        return parts
            .mapIndexed { i, part ->
                if (part.length > 1 || (i == last && i > 0)) part.replaceFirstChar { it.uppercase() } else part
            }.joinToString("+")
    }
}
