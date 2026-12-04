package cox.tui

import kotlin.test.Test
import kotlin.test.assertEquals

/** `keybindings.toml` read by the kit's TOML reader, end to end (the archive's `keymap_rebinds_send`). */
class KeybindingsTomlTest {
    @Test
    fun rebindsSendFromTheFile() {
        val loaded =
            KeymapLoader.load(
                keybindingsToml("send = \"ctrl+enter\"\nmode.cycle = [\"shift+tab\"]\n"),
                emptyList(),
            )
        assertEquals(emptyList(), loaded.warnings)
        assertEquals(
            listOf("Ctrl+Enter" to "send", "Shift+Tab" to "mode.cycle"),
            loaded.keymap.rows(KeyContext.Idle).take(2),
        )
        val clash =
            KeymapLoader.load(
                keybindingsToml("send = \"ctrl+o\"\ntranscript = \"ctrl+o\"\nwarp = \"f1\"\n"),
                emptyList(),
            )
        assertEquals(listOf("Ctrl+O in idle: send and transcript"), clash.keymap.conflicts())
        assertEquals(listOf("keybindings.toml: unknown action \"warp\""), clash.warnings)
    }

    @Test
    fun aBrokenFileIsOneWarningAndTheDefaultsStay() {
        val loaded = KeymapLoader.load(keybindingsToml("send = \n"), emptyList())
        assertEquals(1, loaded.warnings.size, loaded.warnings.toString())
        assertEquals(true, loaded.warnings.single().startsWith("keybindings.toml skipped: "))
        assertEquals(KeyAction.Send, loaded.keymap.resolve(Key.of(KeyCode.Named.Enter), KeyContext.Idle))
    }
}
