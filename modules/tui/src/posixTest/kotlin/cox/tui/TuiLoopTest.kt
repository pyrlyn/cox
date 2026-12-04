package cox.tui

import tessera.core.Size
import tessera.terminal.MouseMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What the loop writes to the terminal, read back from a headless one. */
class TuiLoopTest {
    private val esc = "\u001b"
    private val kittyPush = "$esc[>3u"
    private val kittyPop = "$esc[<u"

    private fun settings(
        caps: Caps = Caps(),
        mouse: Boolean = false,
    ) = LoopSettings(caps, mouse)

    @Test
    fun keyboardFlagsArePushedPerCapsAndPoppedOnExit() {
        val terminal = runLoop(settings(Caps(kittyKeyboard = true, focus = true)), ScriptedApp(), listOf(ctrlC))
        val out = terminal.output
        assertTrue(out.startsWith("$esc[?25l$esc[?2004h$esc[?1004h$kittyPush"), out)
        assertTrue(out.lastIndexOf(kittyPop) > out.lastIndexOf(kittyPush))
        assertFalse(terminal.started)

        val plain = runLoop(settings(), ScriptedApp(), listOf(ctrlC)).output
        assertFalse("$esc[>" in plain, "no keyboard flags without the capability")
        assertFalse("$esc[?1004h" in plain, "no focus reports without the capability")
    }

    @Test
    fun theMouseIsCapturedOnlyWhenEnabled() {
        val off = runLoop(settings(), ScriptedApp(), listOf(ctrlC))
        assertEquals(MouseMode.Off, off.options.mouse)
        assertFalse(Regex("\u001b\\[\\?100[0-3]h").containsMatchIn(off.output), "no mouse capture when disabled")
        val on = runLoop(settings(mouse = true), ScriptedApp(), listOf(ctrlC))
        assertTrue("$esc[?1003h" in on.output)
        assertTrue("$esc[?1003l" in on.output)
    }

    @Test
    fun copyIsWrittenAsOsc52WhereTheTerminalTakesIt() {
        val app = { ScriptedApp(onPress = { listOf(TerminalEffect.Copy("cell text")) }) }
        val copy = TerminalEscapes.copy("cell text")
        assertTrue(copy in runLoop(settings(Caps(osc52 = true)), app(), listOf(press("y"), ctrlC)).output)
        assertFalse(copy in runLoop(settings(), app(), listOf(press("y"), ctrlC)).output)
    }

    @Test
    fun progressIsShownOnlyWithTheCapabilityAndClearedOnExit() {
        val app = { ScriptedApp(onPress = { listOf(TerminalEffect.ShowProgress(Progress.Busy)) }) }
        val shown = runLoop(settings(Caps(osc94 = true)), app(), listOf(press("x"), ctrlC)).output
        val busy = TerminalEscapes.progress(Progress.Busy)
        assertTrue(shown.indexOf(TerminalEscapes.progress(Progress.Idle)) > shown.indexOf(busy), shown)
        assertFalse("]9;4;" in runLoop(settings(), app(), listOf(press("x"), ctrlC)).output)
    }

    @Test
    fun thePointerIsPutBackOnExit() {
        val app = { ScriptedApp(onPress = { listOf(TerminalEffect.Pointer("pointer")) }) }
        val out = runLoop(settings(Caps(osc22 = true), mouse = true), app(), listOf(press("x"), ctrlC)).output
        assertTrue(out.lastIndexOf(TerminalEscapes.defaultPointer) > out.indexOf(TerminalEscapes.pointer("pointer")))
        val noMouse = runLoop(settings(Caps(osc22 = true)), app(), listOf(press("x"), ctrlC)).output
        assertFalse("]22;" in noMouse, "no pointer shapes where the mouse is not captured")
    }

    @Test
    fun eachInsertedCellScrollsTheScreenOnce() {
        val app = {
            ScriptedApp(onPress = { c ->
                if (c == "a") finish("one", "two", "three") else finish("four", "five")
                emptyList()
            })
        }
        val scrolls = Regex("\u001b\\[\\d+[ST]")
        val events = listOf(press("a"), press("b"), ctrlC)
        // At the bottom the lines scroll the rows above the region up (S); at the top they push the region down (T).
        for (row in listOf(23, 0)) {
            val out = runLoop(settings(), app(), events, terminal = headless(cursorRow = row)).output
            assertEquals(2, scrolls.findAll(out).count(), "cursor on row $row: $out")
        }
    }

    @Test
    fun aResizeKeepsEveryPrintedLineOnce() {
        val terminal = headless(cursorRow = 20, quitWhenIdle = false)
        val app =
            ScriptedApp(onTick = { tick ->
                when (tick) {
                    1 -> {
                        finish("line 1", "line 2")
                    }

                    2 -> {
                        terminal.resize(30, 12)
                        // Finished while the new size settles: held back, then printed once.
                        finish("line 3")
                    }

                    RESIZED -> {
                        finish("line 4")
                    }
                }
                if (tick == LAST_TICK) listOf(TerminalEffect.Quit) else emptyList()
            })
        val out = runLoop(settings(), app, emptyList(), terminal = terminal).output
        for (line in (1..4).map { "line $it" }) assertEquals(1, out.split(line).size - 1, "$line in $out")
        assertTrue(app.inputs.contains(LoopInput.Resize(30, 10)), app.inputs.toString())
    }

    private companion object {
        const val RESIZED = 5
        const val LAST_TICK = 7
    }

    @Test
    fun theRegionKeepsTwoRowsOfAShortTerminal() {
        assertEquals(15, TuiLoop.regionRows(Size(80, 40)))
        assertEquals(8, TuiLoop.regionRows(Size(80, 10)))
        assertEquals(1, TuiLoop.regionRows(Size(80, 2)))
    }
}
