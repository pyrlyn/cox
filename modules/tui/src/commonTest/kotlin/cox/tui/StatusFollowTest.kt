package cox.tui

import cox.protocol.CallId
import cox.protocol.Event
import cox.protocol.ItemId
import cox.protocol.ItemKind
import cox.protocol.Job
import cox.protocol.ModelId
import cox.protocol.PermissionMode
import cox.protocol.Tier
import cox.protocol.TurnId
import cox.protocol.Usage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val INPUT_TOKENS = 1200
private const val OUTPUT_TOKENS = 40
private const val LATENCY_MS = 900L

/** The status row as the plain surface keeps it: the row's events alone, printed as one line of text. */
class StatusFollowTest {
    private val turn = TurnId.new()

    private fun State.follow(vararg events: Event) = events.forEach { StatusLine.follow(this, it) }

    @Test
    fun theTextIsEverySegmentJoinedBySeparators() {
        val state = fresh()
        state.follow(
            Event.TurnStarted(turn, 1, Job.Main, Tier.CODE, ModelId("scripted")),
            Event.Usage(turn, Usage(INPUT_TOKENS, OUTPUT_TOKENS, 0, 0, false, 0.0, LATENCY_MS)),
            Event.TurnDone(turn, cox.protocol.StopReason.EndTurn),
        )
        assertEquals(
            "scripted · ctx ▱▱▱▱▱ 0% · \$0.00/5 · workspace-write · 0 tasks · cache 0% · [default]",
            StatusLine.text(state),
        )
    }

    @Test
    fun aRunningTurnSaysSoUntilItIsDone() {
        val state = fresh()
        state.follow(Event.TurnStarted(turn, 1, Job.Main, Tier.CODE, ModelId("m")))
        assertTrue(StatusLine.text(state).endsWith("working"), StatusLine.text(state))
        state.follow(Event.TurnDone(turn, cox.protocol.StopReason.EndTurn))
        assertFalse("working" in StatusLine.text(state))
    }

    /** The archive's T50.5 check: `/permissions plan` reaches the row through the session's `StateChanged`. */
    @Test
    fun theModeFollowsTheSessionsStateChanged() {
        val state = fresh()
        assertFalse("plan" in StatusLine.text(state))
        state.follow(Event.StateChanged(PermissionMode.PLAN))
        assertTrue("[plan]" in StatusLine.text(state), StatusLine.text(state))
    }

    @Test
    fun nothingButTheRowIsFolded() {
        val state = fresh()
        val item = ItemId.new()
        state.follow(
            Event.ItemStarted(item, ItemKind.AssistantMessage("hi")),
            Event.ItemDone(item),
            Event.QuestionAsked(CallId.new(), "which?", listOf("a")),
        )
        assertTrue(state.transcript.isEmpty())
        assertNull(state.modal)
    }
}
