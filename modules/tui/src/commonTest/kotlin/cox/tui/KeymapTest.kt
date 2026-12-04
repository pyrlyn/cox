package cox.tui

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The archive's keymap tests (keymap.rs); the TOML file is given as the tree the kit's reader makes of it. */
class KeymapTest {
    private val ctrl = Modifier.Ctrl
    private val shift = Modifier.Shift

    private fun table(pairs: List<Pair<String, JsonElement>>): JsonObject = JsonObject(pairs.toMap())

    private fun toml(pairs: List<Pair<String, JsonElement>>): Result<JsonObject> = Result.success(table(pairs))

    private fun keys(vararg keys: String): JsonElement = JsonArray(keys.map(::JsonPrimitive))

    private fun key(text: String): JsonElement = JsonPrimitive(text)

    @Test
    fun everyActionHasAKeymapRow() {
        KEYMAP.forEach { assertNotNull(KeySpec.parse(it.key), "KEYMAP key ${it.key} does not parse") }
        KeyAction.entries.forEach { assertTrue(it.contexts.isNotEmpty(), "${it.id} has no KEYMAP row") }
        assertEquals(emptyList(), Keymap.default().conflicts())
    }

    @Test
    fun parsesChords() {
        assertEquals(Key.of(KeyCode.Named.Enter, ctrl), KeySpec.parse("ctrl+enter"))
        assertEquals(Key.char("m", Modifier.Alt), KeySpec.parse("Alt+M"))
        assertEquals(KeySpec.normalize(Key.of(KeyCode.Named.BackTab, shift)), KeySpec.parse("shift+tab"))
        assertEquals(KeySpec.normalize(Key.char("?", shift)), KeySpec.parse("?"))
        assertEquals(Key(KeyCode.F(5), setOf(ctrl, shift)), KeySpec.parse("ctrl+shift+f5"))
        assertNull(KeySpec.parse("ctrl+x ctrl+s"))
        assertNull(KeySpec.parse("hyper+k"))
        assertEquals("Ctrl+Enter", KeySpec.shown("ctrl+enter"))
        assertEquals("Alt+M", KeySpec.shown("alt+m"))
        val map = Keymap.default()
        assertEquals(KeyAction.ModeCycle, map.resolve(Key.of(KeyCode.Named.BackTab, shift), KeyContext.Idle))
        assertNull(map.resolve(Key.of(KeyCode.Named.Tab), KeyContext.Idle))
        assertEquals(KeyAction.Help, map.resolve(Key.char("?", shift), KeyContext.Idle))
    }

    @Test
    fun rebindsSend() {
        // `mode.cycle = ["shift+tab"]` is a dotted key, so the reader nests it.
        val file = toml(listOf("send" to key("ctrl+enter"), "mode" to table(listOf("cycle" to keys("shift+tab")))))
        val loaded = KeymapLoader.load(file, emptyList())
        assertEquals(emptyList(), loaded.warnings)
        val map = loaded.keymap
        val ctrlEnter = Key.of(KeyCode.Named.Enter, ctrl)
        assertEquals(KeyAction.Send, map.resolve(ctrlEnter, KeyContext.Idle))
        assertEquals(KeyAction.SendNow, map.resolve(ctrlEnter, KeyContext.Running))
        assertNull(map.resolve(Key.of(KeyCode.Named.Enter), KeyContext.Idle))
        assertEquals(KeyAction.ModeCycle, map.resolve(Key.of(KeyCode.Named.BackTab, shift), KeyContext.Idle))
        assertEquals(listOf("Ctrl+Enter" to "send", "Shift+Tab" to "mode.cycle"), map.rows(KeyContext.Idle).take(2))
        assertEquals(emptyList(), map.conflicts())

        val clashing = toml(listOf("send" to key("ctrl+o"), "transcript" to key("ctrl+o"), "warp" to key("f1")))
        val clash = KeymapLoader.load(clashing, emptyList())
        assertEquals(listOf("Ctrl+O in idle: send and transcript"), clash.keymap.conflicts())
        assertEquals(listOf("keybindings.toml: unknown action \"warp\""), clash.warnings)
    }

    @Test
    fun claudeImportMapsKnownCommands() {
        val claude =
            listOf(
                "ctrl+s" to "chat:submit",
                "ctrl+j" to "chat:newline",
                "alt+t" to "app:toggleTranscript",
                "ctrl+e" to "chat:externalEditor",
                "ctrl+x ctrl+k" to "chat:cycleMode",
            )
        val loaded = KeymapLoader.load(toml(listOf("newline" to key("shift+enter"))), claude)
        val map = loaded.keymap
        assertEquals(KeyAction.Send, map.resolve(Key.char("s", ctrl), KeyContext.Idle))
        assertEquals(KeyAction.Send, map.resolve(Key.of(KeyCode.Named.Enter), KeyContext.Idle))
        assertEquals(KeyAction.Transcript, map.resolve(Key.char("t", Modifier.Alt), KeyContext.Running))
        assertNull(map.resolve(Key.char("j", ctrl), KeyContext.Idle), "keybindings.toml replaced newline")
        assertEquals(2, loaded.skipped.size, loaded.skipped.toString())
        assertEquals(emptyList(), loaded.warnings)
    }

    @Test
    fun badFilesAreWarningsNotFailures() {
        val broken = KeymapLoader.load(Result.failure(IllegalArgumentException("line 1: expected =")), emptyList())
        assertEquals(listOf("keybindings.toml skipped: line 1: expected ="), broken.warnings)
        val numeric = KeymapLoader.load(toml(listOf("send" to JsonPrimitive(1))), emptyList())
        assertEquals(listOf("keybindings.toml: send: a key or a list of keys"), numeric.warnings)
        assertEquals(KeyAction.Send, numeric.keymap.resolve(Key.of(KeyCode.Named.Enter), KeyContext.Idle))
    }

    @Test
    fun readsClaudeKeybindingsJson() {
        val text =
            """{"bindings": [{"context": "Chat", "bindings": {"ctrl+s": "chat:submit", "ctrl+u": null}},
               {"context": "Global", "bindings": {"ctrl+t": "app:toggleTranscript"}}]}"""
        val read = KeymapLoader.claudeKeybindings(text, "/home/k.json")
        assertEquals(listOf("ctrl+s" to "chat:submit", "ctrl+t" to "app:toggleTranscript"), read.bindings)
        assertEquals(emptyList(), read.notices)
        val bad = KeymapLoader.claudeKeybindings("[1]", "/home/k.json")
        assertEquals(listOf("claude keybindings /home/k.json skipped: the file is not a JSON JsonObject"), bad.notices)
        assertEquals(1, KeymapLoader.claudeKeybindings("{", "/home/k.json").notices.size)
    }
}
