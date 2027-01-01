package cox.tui

import cox.protocol.CallId
import cox.protocol.CheckpointFile
import cox.protocol.CheckpointKind
import cox.protocol.Event
import cox.protocol.ItemId
import cox.protocol.ItemKind
import cox.protocol.Job
import cox.protocol.ModelId
import cox.protocol.Risk
import cox.protocol.StopReason
import cox.protocol.Submission
import cox.protocol.Tier
import cox.protocol.ToolCall
import cox.protocol.ToolResult
import cox.protocol.TurnId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * One finished user turn with [files] checkpointed paths, fed the way the core's rewind tests feed it; the archive's
 * `rewind_turn`.
 */
internal fun rewindTurn(
    state: State,
    seq: Int,
    text: String,
    files: Int,
) {
    val turn = TurnId.new()
    session(state, Event.TurnStarted(turn, seq, Job.Main, Tier.CODE, ModelId("claude-sonnet-5")))
    session(state, Event.ItemStarted(ItemId.new(), ItemKind.UserMessage(text, emptyList())))
    if (files > 0) {
        val paths = (0 until files).map { CheckpointFile("/w/f$it.rs", CheckpointKind.PRE) }
        session(state, Event.Checkpoint(turn, CallId.new(), paths))
    }
    session(state, Event.TurnDone(turn, StopReason.EndTurn))
}

/** `/rewind` (the archive's `tests/it/rewind.rs`): the timeline, the what-to-restore step, `Esc Esc`, `Rewound`. */
class RewindTest {
    private fun twoTurns(): State =
        fresh().also {
            rewindTurn(it, 1, "add the cache column", CACHE_FILES)
            rewindTurn(it, 2, "now a very long prompt that the timeline shortens so the row stays one line", 0)
        }

    private fun planTurn(
        state: State,
        seq: Int,
        step: String,
    ) {
        val turn = TurnId.new()
        val call = ToolCall(CallId.new(), "todo", JsonObject(emptyMap()), Risk.READ_ONLY, "1 item")
        val items = Json.parseToJsonElement("""[{"id":"1","text":"$step","state":"pending"}]""")
        session(state, Event.TurnStarted(turn, seq, Job.Main, Tier.CODE, ModelId("claude-sonnet-5")))
        session(state, Event.ItemStarted(ItemId.new(), ItemKind.UserMessage("plan: $step", emptyList())))
        session(state, Event.ToolCallRequested(call))
        session(state, Event.ToolCallDone(call.id, ToolResult(true, step, null, 0, 1, null, items)))
        session(state, Event.TurnDone(turn, StopReason.EndTurn))
    }

    private fun picker(state: State): Picker = assertIs<Modal.Choose>(state.modal, "no picker").picker

    @Test
    fun rewindTimelineSnapshot() {
        val state = twoTurns()
        typeLine(state, "/rewind")
        assertEquals(PickerKind.Rewind, picker(state).kind)
        val rows = picker(state).matches.joinToString("\n")
        assertEquals(InstaSnapshot.fixture("it/it__rewind__rewind_timeline_snapshot.snap").body, rows)
    }

    @Test
    fun rewindChoiceThenWhatBecomesASubmission() {
        val state = twoTurns()
        typeLine(state, "/rewind")
        // Newest first: Down selects T1.
        press(state, KeyCode.Named.Down)
        assertEquals(emptyList(), press(state, KeyCode.Named.Enter))
        assertEquals(PickerKind.RewindWhat, picker(state).kind)
        // `code` is the second row.
        press(state, KeyCode.Named.Down)
        val cmds = press(state, KeyCode.Named.Enter)
        assertEquals(listOf<Cmd>(Cmd.Submit(Submission.Rewind(1, code = true, conversation = false))), cmds)
        assertNull(state.modal)
    }

    @Test
    fun escEscOnAnEmptyComposerOpensTheTimeline() {
        val state = twoTurns()
        press(state, KeyCode.Named.Esc)
        assertNull(state.modal)
        repeat(State.ESC_ESC_TICKS.toInt()) { update(state, Msg.Tick) }
        press(state, KeyCode.Named.Esc)
        assertEquals(PickerKind.Rewind, picker(state).kind)

        // Too slow, or with text in the composer, it is just Esc.
        val slow = twoTurns()
        press(slow, KeyCode.Named.Esc)
        repeat(State.ESC_ESC_TICKS.toInt() + 1) { update(slow, Msg.Tick) }
        press(slow, KeyCode.Named.Esc)
        assertNull(slow.modal)
        val typed = twoTurns()
        press(typed, Key.char("x"))
        press(typed, KeyCode.Named.Esc)
        press(typed, KeyCode.Named.Esc)
        assertNull(typed.modal)
    }

    @Test
    fun rewoundConversationCutsTheTranscriptAtTheTurn() {
        val state = twoTurns()
        assertEquals(2, state.turns.size)
        session(state, Event.Rewound(2, code = false, conversation = true, emptyList(), emptyList()))
        assertEquals(1, state.turns.size)
        assertEquals("add the cache column", assertIs<Cell.User>(state.transcript.last()).text)
        // A code-only rewind leaves the transcript alone.
        session(state, Event.Rewound(1, code = true, conversation = false, listOf("/w/f0.rs"), emptyList()))
        assertEquals(1, state.turns.size)
    }

    /** The panel shows what the model still knows: the list of a rewound turn is gone, the one before it is back. */
    @Test
    fun rewoundConversationRestoresThePlanBeforeTheTurn() {
        val state = fresh()
        planTurn(state, 1, "read the loop")
        planTurn(state, 2, "write the cells")
        rewindTurn(state, LAST_PLAN_SEQ, "no plan in this one", 0)
        session(state, Event.Rewound(2, code = true, conversation = false, emptyList(), emptyList()))
        assertEquals(listOf("write the cells"), state.todo.map { it.text })
        session(state, Event.Rewound(2, code = false, conversation = true, emptyList(), emptyList()))
        assertEquals(listOf("read the loop"), state.todo.map { it.text })
        session(state, Event.Rewound(1, code = false, conversation = true, emptyList(), emptyList()))
        assertEquals(emptyList(), state.todo)
    }

    /** `/undo` is a code-only rewind of the last turn, `/redo` the core's one-step way back. */
    @Test
    fun undoAndRedoSubmitOneStep() {
        val empty = fresh()
        assertEquals(emptyList(), typeLine(empty, "/undo"))
        assertTrue(assertIs<Cell.Notice>(empty.transcript.last()).text.startsWith("undo:"))
        val state = twoTurns()
        val undo = Cmd.Submit(Submission.Rewind(2, code = true, conversation = false))
        assertEquals(listOf<Cmd>(undo), typeLine(state, "/undo"))
        assertEquals(listOf<Cmd>(Cmd.Submit(Submission.Redo)), typeLine(state, "/redo"))
    }

    /** A busy session and an empty one say why there is no timeline instead of opening an empty picker. */
    @Test
    fun timelineNeedsAnIdleSessionWithTurns() {
        val empty = fresh()
        typeLine(empty, "/rewind")
        assertNull(empty.modal)
        assertEquals("nothing to rewind yet", assertIs<Cell.Notice>(empty.transcript.last()).text)
        val busy = twoTurns()
        busy.status.busy = true
        openRewind(busy)
        assertNull(busy.modal)
        assertEquals("rewind: interrupt the turn first", assertIs<Cell.Notice>(busy.transcript.last()).text)
    }

    @Test
    fun turnEntryRowsAndTheirTurn() {
        assertEquals("T7 · 3 files · \"add the cache column\"", turnEntry(SEQ, CACHE_FILES, "add  the\ncache column"))
        assertEquals(SEQ, turnOfEntry(turnEntry(SEQ, 0, "x")))
        assertNull(turnOfEntry("both — files and conversation"))
    }

    private companion object {
        const val CACHE_FILES = 3
        const val SEQ = 7
        const val LAST_PLAN_SEQ = 3
    }
}
