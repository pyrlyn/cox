package cox.tui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ComposerTest {
    private val enter = Key.of(KeyCode.Named.Enter)

    private fun type(
        c: Composer,
        text: String,
    ) = TextLines.codePoints(text).forEach { c.key(Key.char(it), busy = false) }

    @Test
    fun shiftAndCtrlEnterInsertANewlineWhileIdle() {
        val c = Composer()
        type(c, "first")
        assertEquals(ComposerEdit.Nothing, c.key(Key.of(KeyCode.Named.Enter, Modifier.Shift), busy = false))
        assertEquals("first\n", c.text)
        assertEquals(2, c.lineCount)
        c.key(Key.of(KeyCode.Named.Enter, Modifier.Ctrl), busy = false)
        assertEquals("first\n\n", c.text)
    }

    @Test
    fun ctrlEnterWhileBusyIsSendNowAndShiftEnterStaysANewline() {
        val c = Composer()
        type(c, "now")
        c.key(Key.of(KeyCode.Named.Enter, Modifier.Shift), busy = true)
        assertEquals(ComposerEdit.SendNow("now\n"), c.key(Key.of(KeyCode.Named.Enter, Modifier.Ctrl), busy = true))
        assertEquals("", c.text)
    }

    @Test
    fun enterSubmitsAndUpBrowsesWhatWasSent() {
        val c = Composer()
        assertEquals(ComposerEdit.Nothing, c.key(enter, busy = false), "an empty composer sends nothing")
        type(c, "one")
        assertEquals(ComposerEdit.Submit("one"), c.key(enter, busy = false))
        type(c, "two")
        c.key(enter, busy = false)
        assertEquals(listOf("one", "two"), c.history)
        c.key(Key.of(KeyCode.Named.Up), busy = false)
        assertEquals("two", c.text)
        c.key(Key.of(KeyCode.Named.Up), busy = false)
        assertEquals("one", c.text)
        c.key(Key.of(KeyCode.Named.Down), busy = false)
        assertEquals("two", c.text)
        c.key(Key.of(KeyCode.Named.Down), busy = false)
        assertEquals("", c.text)
    }

    @Test
    fun sigilsOpenThePickersAndTabTakesTheToken() {
        val c = Composer()
        assertEquals(ComposerEdit.OpenCommands, c.key(Key.char("/"), busy = false))
        assertEquals(ComposerEdit.OpenFiles, Composer().key(Key.char("@"), busy = false))
        assertEquals(ComposerEdit.OpenHistory, c.key(Key.char("r", Modifier.Ctrl), busy = false))
        c.setText("look at @mai")
        assertEquals(ComposerToken('@', "mai"), c.takeToken())
        assertEquals("look at @", c.text)
        c.setText("/hel")
        assertEquals(ComposerToken('/', "hel"), c.takeToken())
        c.setText("a /hel")
        assertNull(c.takeToken(), "a slash command is the whole first line")
        assertEquals(ComposerEdit.Nothing, c.key(Key.of(KeyCode.Named.Tab), busy = false))
        assertEquals("a /hel", c.text)
    }

    @Test
    fun pasteInsertsWithoutSubmitting() {
        val c = Composer()
        c.insert("git log\n--oneline")
        assertEquals("git log\n--oneline", c.text)
        assertEquals(2, c.lineCount)
        assertEquals(Pos(1, 9), c.cursor)
    }
}
