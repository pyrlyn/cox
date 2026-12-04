package cox.tui

import tessera.terminal.KeyEvent
import tessera.terminal.KeyEventKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import tessera.terminal.KeyCode as TesseraKey

class KeyEventsTest {
    @Test
    fun tesseraKeysBecomeCommonKeys() {
        assertEquals(Key.char("a"), KeyEvent(TesseraKey.Char, "a").toKey())
        assertEquals(Key.char("A"), KeyEvent(TesseraKey.Char, "A").toKey())
        assertEquals(Key.of(KeyCode.Named.Enter, Modifier.Ctrl), KeyEvent(TesseraKey.Enter, ctrl = true).toKey())
        assertEquals(Key.of(KeyCode.Named.Esc), KeyEvent(TesseraKey.Escape).toKey())
        assertEquals(Key(KeyCode.F(5), setOf(Modifier.Shift)), KeyEvent(TesseraKey.F5, shift = true).toKey())
        assertEquals(Key(KeyCode.F(12)), KeyEvent(TesseraKey.F12).toKey())
        assertNull(KeyEvent(TesseraKey.Enter, kind = KeyEventKind.Release).toKey())
        assertEquals(Key.of(KeyCode.Named.Enter), KeyEvent(TesseraKey.Enter, kind = KeyEventKind.Repeat).toKey())
    }

    @Test
    fun shiftTabFromTheTerminalCyclesTheMode() {
        val key = KeyEvent(TesseraKey.Tab, shift = true).toKey()
        assertEquals(KeyAction.ModeCycle, Keymap.default().resolve(requireNotNull(key), KeyContext.Idle))
        assertEquals(KeyAction.Quit, Keymap.default().resolve(requireNotNull(ctrlKey("c")), KeyContext.Idle))
    }

    private fun ctrlKey(c: String) = KeyEvent(TesseraKey.Char, c, ctrl = true).toKey()
}
