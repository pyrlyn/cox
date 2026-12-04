package cox.tui

import cox.protocol.CallId
import cox.protocol.Event
import cox.protocol.PermissionMode
import cox.protocol.Risk
import cox.protocol.Submission
import cox.protocol.ToolCall
import cox.protocol.ToolResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import tessera.widgets.StatusSegment
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private fun statusFixture(name: String) = "it/it__status__$name.snap"

/** The archive's status snapshots that need a width: the row fitted to it, and the frames around it. */
class StatusScreensTest {
    /** The row fitted to [width], as text: the archive printed the fitted line, which a buffer would cut. */
    private fun fitted(
        state: State,
        width: Int,
    ): String {
        val segments = statusSegments(state, Paint(state.depth))
        val sep = StatusLine.separator(state)
        return StatusSegment.fit(segments, width, TERMINAL_COLUMNS.of(sep)).joinToString(sep) { s ->
            s.content.spans.joinToString("") { it.text }
        }
    }

    /** Droppable segments fall off as the row narrows; the fit counts cells, where the archive counted bytes. */
    @Test
    fun statusAt60100And160Columns() {
        val state = scene()
        finishedTurn(state, "claude-sonnet-5", 4.2, 82_000)
        state.status.cacheRatio = 0.6
        state.git = GitStatus("main", 12, 3)
        val wide = fitted(state, 160)
        listOf("sonnet-5", "ctx ", "$4.20/5", "workspace-write", "0 tasks", "cache 60%", "⎇ main +12 −3").forEach {
            assertTrue(it in wide, wide)
        }
        assertFixture(statusFixture("status_wide_160"), wide)
        val mid = fitted(state, 90)
        assertTrue("ctx " in mid && "⎇ main" in mid && "cache 60%" !in mid, mid)
        assertFixtureCorrected(statusFixture("status_mid_100"), mid)
        val narrow = fitted(state, 60)
        assertTrue("ctx " in narrow && "$4.20/5" in narrow && "workspace-write" !in narrow, narrow)
        assertFixture(statusFixture("status_narrow_60"), narrow)
    }

    /** The countdown is the right-most droppable segment, so it goes before `cache`. */
    @Test
    fun theLoopCountdownDropsFirst() {
        val state = scene()
        finishedTurn(state, "claude-sonnet-5", 0.1, 10)
        state.status.cacheRatio = 0.6
        state.activeLoop = Loop("go", 3_000, state.tick + 2_520, 5.0, 0.0)
        val with = StatusLine.line(state).text
        val mid = fitted(state, TERMINAL_COLUMNS.of(with) - 1)
        assertFalse('↻' in mid, mid)
        assertTrue("cache 60%" in mid, mid)
    }

    /** The title a `TitleSet` carries shows before the mode badge, and `/rename` submits the user's title. */
    @Test
    fun showsTheSessionTitleAndRenameSubmitsIt() {
        val state = scene(PermissionMode.PLAN)
        finishedTurn(state, "claude-sonnet-5", 0.41, 60_000)
        state.ev(Event.TitleSet("Fix the ledger"))
        assertFixture(
            statusFixture("status_line_shows_the_session_title_and_rename_submits_it"),
            BufferSnapshots.plain(View.render(state, 120, 3)),
        )
        val sent = typeLine(state, "/rename Ledger fix")
        assertTrue(Cmd.Submit(Submission.Rename("Ledger fix")) in sent, "$sent")
    }

    @Test
    fun todoShowsThePanelFromTheToolOutput() {
        val state = scene()
        val id = CallId.new()
        state.ev(Event.ToolCallRequested(ToolCall(id, "todo", JsonObject(emptyMap()), Risk.READ_ONLY, "3 items")))
        val items =
            """[{"id":"1","text":"read the loop","state":"done"},""" +
                """{"id":"2","text":"write cells","state":"in_progress"},""" +
                """{"id":"3","text":"snapshots","state":"pending"}]"""
        val visible = "[x] 1: read the loop\n[~] 2: write cells\n[ ] 3: snapshots"
        state.ev(Event.ToolCallDone(id, ToolResult(true, visible, null, 0, 1, null, Json.parseToJsonElement(items))))
        assertTrue(typeLine(state, "/todo").isEmpty())
        assertFixtureCorrected(
            statusFixture("command_todo_shows_the_panel_from_the_tool_output"),
            BufferSnapshots.plain(View.render(state, 60, 8)),
        )
    }
}
