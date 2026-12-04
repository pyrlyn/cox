package cox.tui

import tessera.terminal.KeyEvent
import tessera.terminal.KeyEventKind
import tessera.terminal.KeyCode as TesseraKey

private val named: Map<TesseraKey, KeyCode> =
    mapOf(
        TesseraKey.Enter to KeyCode.Named.Enter,
        TesseraKey.Tab to KeyCode.Named.Tab,
        TesseraKey.Backspace to KeyCode.Named.Backspace,
        TesseraKey.Escape to KeyCode.Named.Esc,
        TesseraKey.Up to KeyCode.Named.Up,
        TesseraKey.Down to KeyCode.Named.Down,
        TesseraKey.Left to KeyCode.Named.Left,
        TesseraKey.Right to KeyCode.Named.Right,
        TesseraKey.Home to KeyCode.Named.Home,
        TesseraKey.End to KeyCode.Named.End,
        TesseraKey.PageUp to KeyCode.Named.PageUp,
        TesseraKey.PageDown to KeyCode.Named.PageDown,
        TesseraKey.Insert to KeyCode.Named.Insert,
        TesseraKey.Delete to KeyCode.Named.Delete,
    )

/**
 * The common [Key] for a tessera key event, or `null` for a release: only push-to-talk will care when a key comes up,
 * and it arrives with voice (K10). tessera applies Shift to a character itself (`A`), so Shift stays only on the keys
 * that are not characters, as the keymap expects.
 */
public fun KeyEvent.toKey(): Key? {
    if (kind == KeyEventKind.Release) return null
    val code =
        when (code) {
            TesseraKey.Char -> KeyCode.Char(char)
            in named -> named.getValue(code)
            else -> KeyCode.F(code.ordinal - TesseraKey.F1.ordinal + 1)
        }
    val modifiers =
        buildSet {
            if (ctrl) add(Modifier.Ctrl)
            if (alt) add(Modifier.Alt)
            if (shift) add(Modifier.Shift)
        }
    return Key(code, modifiers)
}
