package cox.tui

import cox.protocol.CallId
import cox.protocol.CoxJson
import cox.protocol.Event
import cox.protocol.PermissionMode
import cox.protocol.Risk
import cox.protocol.Submission
import cox.protocol.TaskId
import cox.protocol.Tier
import cox.protocol.ToolCall
import cox.protocol.ToolResult
import cox.render.Glyphs
import cox.render.Highlighter
import cox.render.renderMarkdown
import kotlinx.serialization.json.JsonObject
import tessera.core.Buffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The width the archive's cell snapshots are drawn at. */
private const val WIDTH = 60

private fun cellFixture(name: String) = "it/it__cells__$name.snap"

/** The archive's golden event stream, with the ticks around it that give the running bash call an elapsed time. */
private fun replay(): State {
    val state = scene()
    repeat(3) { update(state, Msg.Tick) }
    TuiEventFixtures.files.getValue("transcript.jsonl").lines().filter { it.isNotBlank() }.forEach {
        state.ev(CoxJson.decodeFromString(Event.serializer(), it))
    }
    repeat(14) { update(state, Msg.Tick) }
    return state
}

/**
 * One cell as the archive's tests printed it: each line's text (`Line::to_string`), not a buffer, so the cell a wide
 * glyph covers is not printed; trailing spaces trimmed.
 */
internal fun State.text(cell: Cell): String {
    val rows = View.cell(cell, look(WIDTH), Paint(depth))
    return (0 until rows.height).joinToString("\n") { y ->
        (0 until rows.width)
            .map { rows.symbol(it, y) }
            .filter { it != Buffer.CONTINUATION }
            .joinToString("")
            .trimEnd()
    }
}

private fun State.tool(name: String): Cell = transcript.first { it is Cell.Tool && it.call.name == name }

/** The archive's cell snapshots, replayed from its golden event stream. */
class CellsTest {
    @Test
    fun userListsAttachments() {
        val s = replay()
        assertFixture(cellFixture("cell_user_lists_attachments"), s.text(s.transcript.first { it is Cell.User }))
    }

    @Test
    fun assistantRendersMarkdownWrapped() {
        val s = replay()
        val reply = s.transcript.first { it is Cell.Assistant }
        assertFixture(cellFixture("cell_assistant_renders_markdown_wrapped"), s.text(reply))
    }

    @Test
    fun thinkingCollapsesUntilCtrlT() {
        val s = replay()
        val collapsed = s.text(s.transcript.first { it is Cell.Thinking })
        update(s, Msg.Press(Key.char("t", Modifier.Ctrl)))
        val expanded = s.text(s.transcript.first { it is Cell.Thinking })
        assertFixture(cellFixture("cell_thinking_collapses_until_ctrl_t"), "$collapsed\n---\n$expanded")
    }

    @Test
    fun toolFoldsOutputAndHintsExpand() {
        val s = replay()
        assertFixture(cellFixture("cell_tool_folds_output_and_hints_expand"), s.text(s.tool("read")))
    }

    @Test
    fun toolRunningShowsSpinnerAndElapsed() {
        val s = replay()
        assertFixture(cellFixture("cell_tool_running_shows_spinner_and_elapsed"), s.text(s.tool("bash")))
    }

    /** Under reduced motion a running card is the same frame whatever the tick: one still glyph, `running`. */
    @Test
    fun reducedMotionSpinnerIsStatic() {
        val s = replay()
        s.still = true
        val before = s.text(s.tool("bash"))
        repeat(7) { update(s, Msg.Tick) }
        assertEquals(before, s.text(s.tool("bash")))
        assertFixture(cellFixture("reduced_motion_spinner_is_static"), before)
    }

    /** A table wider than the viewport reads as `Header: value` records; one that fits stays a table. */
    @Test
    fun tableFallsBackToRecordsAt50Columns() {
        val md =
            "| crate | owns | depends on |\n| --- | --- | --- |\n" +
                "| cox-core | the agent loop as a state machine | cox-protocol |\n" +
                "| cox-tui | the ratatui app in TEA form | cox-core, cox-protocol |\n"
        val s = scene()
        val render = { width: Int ->
            BufferSnapshots.plain(Paint(s.depth).rows(renderMarkdown(md, s.look(width)), width))
        }
        assertTrue(render(120).startsWith("crate "), render(120))
        assertFixture(cellFixture("table_falls_back_to_records_at_50_columns"), render(50))
    }

    @Test
    fun noticeErrorAndSummary() {
        val s = replay()
        val rest = s.transcript.filter { it is Cell.Notice || it is Cell.Error || it is Cell.Summary }
        assertFixture(cellFixture("cell_notice_error_and_summary"), rest.joinToString("\n") { s.text(it) })
    }
}

/** The archive's tool card snapshots, each from one isolated call. */
class CardsTest {
    private fun State.requested(
        name: String,
        subject: String,
        risk: Risk,
    ): CallId =
        CallId.new().also { ev(Event.ToolCallRequested(ToolCall(it, name, JsonObject(emptyMap()), risk, subject))) }

    private fun State.done(
        id: CallId,
        ok: Boolean,
    ) = ev(Event.ToolCallDone(id, ToolResult(ok, "", null, 0, 8, null)))

    /** Twenty lines, enough to fold, and bash's exit trailer for the header's `exit N`. */
    private fun longOutput(exit: Int) = (1..20).joinToString("\n") + "\n[exit $exit in 8ms]"

    private fun State.card(): String = text(transcript.first { it is Cell.Tool })

    @Test
    fun cardPending() {
        val s = scene()
        s.requested("bash", "sleep 5", Risk.EXEC)
        repeat(7) { update(s, Msg.Tick) }
        assertFixture(cellFixture("card_pending"), s.card())
    }

    @Test
    fun cardOkFolded() {
        val s = scene()
        val id = s.requested("bash", "seq 20", Risk.EXEC)
        s.ev(Event.ToolCallOutput(id, longOutput(0)))
        s.done(id, true)
        assertTrue("more lines" in s.card())
        assertFixture(cellFixture("card_ok_folded"), s.card())
    }

    @Test
    fun cardErrorUnfolded() {
        val s = scene()
        val id = s.requested("bash", "seq 20 && exit 1", Risk.EXEC)
        s.ev(Event.ToolCallOutput(id, longOutput(1)))
        s.done(id, false)
        assertFalse("more lines" in s.card())
        assertFixture(cellFixture("card_error_unfolded"), s.card())
    }

    /** `Ctrl+E` reaches through the state and the view into the last card's fold. */
    @Test
    fun ctrlEExpandsTheLastCard() {
        val s = scene()
        val id = s.requested("bash", "seq 20", Risk.EXEC)
        s.ev(Event.ToolCallOutput(id, longOutput(0)))
        s.done(id, true)
        val folded = BufferSnapshots.plain(View.render(s, WIDTH, 60))
        assertTrue("Ctrl+E" in folded, folded)
        update(s, Msg.Press(Key.char("e", Modifier.Ctrl)))
        val expanded = BufferSnapshots.plain(View.render(s, WIDTH, 60))
        assertFalse("more lines" in expanded, expanded)
        assertTrue("│ 20" in expanded, expanded)
    }

    @Test
    fun tsxReadKeepsItsText() {
        val s = scene()
        val id = s.requested("read", "example.tsx", Risk.READ_ONLY)
        s.ev(Event.ToolCallOutput(id, "export const Button = () => {\n  return <button>Click me</button>;\n};\n"))
        s.done(id, true)
        assertFixture(cellFixture("tsx_read_is_highlighted"), s.card())
    }

    @Test
    fun dockerfileReadKeepsItsText() {
        val s = scene()
        val id = s.requested("read", "Dockerfile", Risk.READ_ONLY)
        s.ev(
            Event.ToolCallOutput(
                id,
                "FROM rust:latest\nRUN apt-get update\nCOPY . /app\nWORKDIR /app\nRUN cargo build\n",
            ),
        )
        s.done(id, true)
        assertFixture(cellFixture("dockerfile_read_is_highlighted"), s.card())
    }
}

/** The archive's cell assertions that are not whole-cell snapshots. */
class CellRulesTest {
    /** Every glyph cox draws itself has an ASCII form; the tool output's own `…` is the tool's, not cox's. */
    @Test
    fun asciiGlyphsLeaveNoUnicodeInAnyCell() {
        val s = replay()
        s.glyphs = Glyphs.ASCII
        s.showThinking = true
        val rendered = s.transcript.joinToString("\n") { s.text(it) }.replace("…", "")
        assertTrue(rendered.all { it.code < 128 }, "non-ASCII in ascii mode:\n$rendered")
    }

    /** The read's body goes to the highlighter under its file's extension. */
    @Test
    fun aReadOfARustFileIsHighlightedByItsExtension() {
        val s = replay()
        val asked = mutableListOf<String>()
        s.highlighter = Highlighter { token, _ -> null.also { asked += token } }
        s.text(s.tool("read"))
        assertTrue("rs" in asked, "asked for $asked")
    }

    @Test
    fun taskMessageLabelsTheSpeakerAndDirection() {
        val s = scene()
        val task = TaskId.new()
        s.ev(Event.TaskCreated(task, "explore: find the flaky test", Tier.CHEAP))
        s.ev(Event.TaskMessage(task, task, 1, "found it: flaky_sleep in tests/shell.rs"))
        val says = s.text(s.transcript.first { it is Cell.TaskMessage && it.fromTask })
        s.ev(Event.TaskMessage(task, null, 0, "keep looking"))
        val delivered = s.text(s.transcript.first { it is Cell.TaskMessage && !it.fromTask })
        assertFixture(cellFixture("cell_task_message_labels_the_speaker_and_direction"), "$says\n---\n$delivered")
    }

    /** Plan mode refusing an `edit` is one dim `planned` line with the plan glyph, not a red card. */
    @Test
    fun planModeDenialRendersAsAPlannedLine() {
        val s = scene(PermissionMode.PLAN)
        val id = CallId.new()
        s.ev(Event.ToolCallRequested(ToolCall(id, "edit", JsonObject(emptyMap()), Risk.WRITE, "src/lib.rs")))
        val denial = "permission denied: plan mode: only read-only tools run; describe the change instead"
        s.ev(Event.ToolCallDone(id, ToolResult(false, denial, null, 0, 0, null)))
        val draw = drawCell(s.tool("edit"), s.look(WIDTH))
        assertTrue(draw is CellDraw.Lines && draw.lines.size == 1, "$draw")
        assertTrue(draw.lines[0].spans.all { it.style.fg == s.theme.dim }, "${draw.lines}")
        assertEquals("▷ planned: edit src/lib.rs", s.text(s.tool("edit")))
    }

    /** A `!!` line submits a user shell; its card reads `$ cmd`, and a line typed meanwhile waits behind it. */
    @Test
    fun bangLineCardReadsAsAShellPrompt() {
        val s = scene()
        s.composer.insert("!!ls -1")
        assertEquals(listOf<Cmd>(Cmd.Submit(Submission.UserShell("ls -1", true))), press(s, KeyCode.Named.Enter))
        val id = CallId.new()
        s.ev(Event.ToolCallRequested(ToolCall(id, "bash", JsonObject(emptyMap()), Risk.EXEC, "ls -1")))
        assertTrue(s.status.busy)
        assertEquals("$ ls -1", s.text(s.tool("bash")).lines().first())
        s.composer.insert("next")
        assertTrue(press(s, KeyCode.Named.Enter).isEmpty())
        val cmds = update(s, Msg.Session(Event.ToolCallDone(id, ToolResult(true, "", null, 0, 3, null))))
        assertFalse(s.status.busy)
        val sent = cmds.single() as Cmd.Submit
        assertEquals("next", (sent.submission as Submission.UserTurn).text)
    }
}
