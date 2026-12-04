package cox.tui

import cox.protocol.Level
import cox.protocol.ToolResult
import tessera.terminal.MouseAction
import tessera.terminal.MouseButton
import tessera.terminal.MouseEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val WIDTH = 60
private const val HEIGHT = 20
private const val OUTPUT_LINES = 20
private const val DURATION_MS = 8L
private const val REGION_TOP = 6
private const val COLUMN = 3
private const val ROW_IN_REGION = 2

/** The headless terminal's width, which the loop draws its region at. */
private const val LOOP_WIDTH = 80

/** The rows the view records for the mouse, and the loop's translation of the terminal's rows into the region's. */
class MouseViewTest {
    @Test
    fun theViewRecordsTheRowsThatCarryTranscriptText() {
        val state = fresh()
        for (text in listOf("one", "two")) state.transcript += Cell.Notice(Level.INFO, text)
        View.render(state, WIDTH, HEIGHT)
        val rows = state.hoverRows.text
        // A band of text inside the region, not all of it: the composer and the status row are below.
        assertTrue(rows.first >= 0 && !rows.isEmpty() && rows.last < HEIGHT - 1, rows.toString())
    }

    @Test
    fun aClickOnTheDrawnCardRowsFoldsItAndBack() {
        val state = fresh()
        val body = (1..OUTPUT_LINES).joinToString("\n")
        val result = ToolResult(true, "", null, 0, DURATION_MS, null)
        state.transcript += Cell.Tool(bashCall("seq 20"), "$body\n[exit 0 in 8ms]", result)

        // Unfolding changes how many rows the card takes, so the row to click is read back after each draw.
        fun cardRow(): Int {
            View.render(state, WIDTH, HEIGHT)
            return state.hoverRows.cards
                .single()
                .first.first
        }
        update(state, Msg.Click(cardRow()))
        assertEquals(setOf(0), state.expanded, "a click on the folded card should force it open")
        update(state, Msg.Click(cardRow()))
        assertTrue(state.expanded.isEmpty(), "a second click should fold the card back")
    }

    @Test
    fun theLoopHandsTheAppMouseRowsOfItsOwnRegion() {
        val app = ScriptedApp()
        val terminal = headless(cursorRow = REGION_TOP)
        terminal.send(MouseEvent(MouseAction.Move, MouseButton.None, COLUMN, REGION_TOP + ROW_IN_REGION))
        runLoop(LoopSettings(Caps(), mouse = true), app, listOf(ctrlC), terminal = terminal)
        val moved =
            app.inputs
                .filterIsInstance<LoopInput.Mouse>()
                .single()
                .event
        assertEquals(ROW_IN_REGION, moved.y)
        assertEquals(COLUMN, moved.x)
    }

    @Test
    fun hoveringACardSetsTheActionPointerThroughOsc22() {
        val state = fresh().apply { caps = Caps(osc22 = true) }
        state.transcript += Cell.Tool(bashCall(), "ok", ToolResult(true, "", null, 0, DURATION_MS, null))
        View.render(state, LOOP_WIDTH, TuiLoop.REGION_ROWS)
        val row =
            state.hoverRows.cards
                .single()
                .first.first
        // The first move lands before any frame recorded the card, so only the second one finds it.
        val move = MouseEvent(MouseAction.Move, MouseButton.None, COLUMN, row)
        val settings = LoopSettings(state.caps, mouse = true)
        val out = runLoop(settings, CoxApp(state) {}, listOf(move, move, ctrlC)).output
        assertTrue(TerminalEscapes.pointer("pointer") in out, out)
    }
}
