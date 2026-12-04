package cox.tui

import cox.protocol.ContextBreakdown
import cox.protocol.DecidedBy
import cox.protocol.Decision
import cox.protocol.Event
import cox.protocol.ItemId
import cox.protocol.ItemKind
import cox.protocol.Job
import cox.protocol.Mode
import cox.protocol.ModelId
import cox.protocol.PermissionMode
import cox.protocol.Risk
import cox.protocol.SlashCommand
import cox.protocol.StopReason
import cox.protocol.Submission
import cox.protocol.Tier
import cox.protocol.TurnId
import cox.protocol.Why
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EventFoldTest {
    private fun rings(cmds: List<Cmd>) = cmds.any { it is Cmd.Notify }

    /**
     * `auto` rings on a finished turn, an approval and a question only while the terminal is unfocused; `always`
     * ignores focus, `off` never rings, and an interrupt the user made never does.
     */
    @Test
    fun notifyOnlyWhenUnfocused() {
        val state = fresh()
        assertFalse(rings(session(state, turnDone())))
        update(state, Msg.Focus(false))
        assertEquals(listOf(Cmd.Notify("cox", "turn done")), session(state, turnDone()))
        assertFalse(rings(session(state, turnDone(StopReason.Interrupted))))
        val approval = session(state, Event.ApprovalRequired(bashCall(), Why.Risk(Risk.EXEC)))
        assertEquals(listOf(Cmd.Notify("cox", "approval: bash cargo test")), approval)
        assertTrue(rings(session(state, Event.QuestionAsked(cox.protocol.CallId.new(), "which?"))))
        update(state, Msg.Focus(true))
        state.notify = Notify.ALWAYS
        assertTrue(rings(session(state, turnDone())))
        state.notify = Notify.OFF
        update(state, Msg.Focus(false))
        assertFalse(rings(session(state, turnDone())))
    }

    /** Busy on a turn, paused while an approval waits, busy once answered, idle at the end; nothing without OSC 9;4. */
    @Test
    fun progressFollowsTheTurn() {
        val turn = TurnId.new()
        val call = bashCall()
        val events =
            listOf(
                Event.TurnStarted(turn, 1, Job.Main, Tier.CODE, ModelId("m")),
                Event.TextDelta(ItemId.new(), "working"),
                Event.ApprovalRequired(call, Why.Risk(Risk.EXEC)),
                Event.ApprovalDecided(call.id, Decision.Allow, DecidedBy.USER),
                Event.TurnDone(turn, StopReason.EndTurn),
            )
        val progress = { state: State ->
            events.flatMap { session(state, it) }.filterIsInstance<Cmd.ShowProgress>().map { it.progress }
        }
        val state = fresh()
        state.caps = Caps(osc94 = true)
        assertEquals(listOf(Progress.Busy, Progress.Paused, Progress.Busy, Progress.Idle), progress(state))
        assertEquals(emptyList(), progress(fresh()))
    }

    /** A breakdown sets the window `ctx N%` divides by; one with none keeps the last; `/context` asks no one. */
    @Test
    fun contextBreakdownSetsTheWindow() {
        val state = fresh()
        val event = { window: Int? ->
            Msg.Session(
                Event.ContextBreakdown(TurnId.new(), ContextBreakdown(window, 50_000, 5_000, 20_000, 1_000, 24_000, 0)),
            )
        }
        update(state, event(1_000_000))
        assertEquals(1_000_000, state.status.contextWindow)
        assertEquals(50_000, state.status.contextUsed(), "estimate before usage")
        update(state, event(null))
        assertEquals(1_000_000, state.status.contextWindow)
        assertNull(state.status.context?.window)
        assertEquals(emptyList(), typeCommand(state, "/context"))
        assertEquals(Modal.Context, state.modal)
        press(state, KeyCode.Named.Esc)
        assertNull(state.modal)
    }

    /** A signed thought with no text draws nothing; a streamed one starts empty but unsigned and keeps its cell. */
    @Test
    fun emptySignedThinkingDrawsNoCell() {
        val state = fresh()
        val signed = ItemId.new()
        session(state, Event.ItemStarted(signed, ItemKind.Thinking("", "sig")))
        session(state, Event.ItemDone(signed))
        assertTrue(state.transcript.isEmpty())
        val streamed = ItemId.new()
        session(state, Event.ItemStarted(streamed, ItemKind.Thinking("", null)))
        assertEquals(streamed, assertIs<Cell.Thinking>(state.transcript.last()).item)
    }

    /**
     * Entering architect asks the think price once; a yes rides on every architect turn, a repeat does not ask
     * again, leaving forgets it, and a no sends `/mode editor`.
     */
    @Test
    fun architectConfirmationIsAskedOnce() {
        val architect = Event.ModeChanged(Mode.ARCHITECT, PermissionMode.PLAN)
        val state = fresh()
        session(state, architect)
        assertIs<Modal.Question>(state.modal)
        assertEquals(PermissionMode.PLAN, state.mode)
        assertEquals(emptyList(), press(state, Key.char("1")))
        assertNull(state.modal)
        val confirmed = { (userTurn(state, "go") as Submission.UserTurn).confirmThink }
        assertTrue(confirmed())
        session(state, architect)
        assertNull(state.modal, "asked once per stretch")
        session(state, Event.ModeChanged(Mode.EDITOR, PermissionMode.DEFAULT))
        assertFalse(confirmed(), "editor turns never confirm think")
        session(state, architect)
        assertIs<Modal.Question>(state.modal)
        assertEquals(
            listOf(Cmd.Submit(Submission.Command(SlashCommand("mode", listOf("editor"))))),
            press(state, Key.char("2")),
        )
        assertFalse(confirmed())
    }

    /** Cells leaving for scrollback shift the turn marks and the opened cards with them. */
    @Test
    fun takeFinishedRebasesIndices() {
        val state = fresh()
        state.transcript += Cell.User("one")
        state.transcript += Cell.User("two")
        state.transcript += Cell.Tool(bashCall())
        state.turns += TurnRow(1, "one", 0, 0)
        state.turns += TurnRow(2, "two", 0, 1)
        state.expanded += 2
        assertEquals(2, state.takeFinished().size)
        assertEquals(listOf(0, 0), state.turns.map { it.cellAt })
        assertEquals(setOf(0), state.expanded)
    }
}
