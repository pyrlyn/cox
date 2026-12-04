package cox.tui

import cox.protocol.Event
import cox.protocol.ItemId
import cox.protocol.ItemKind
import cox.protocol.Presence
import cox.protocol.PresenceStatus
import cox.protocol.SessionId
import cox.protocol.TaskId
import cox.protocol.Tier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

internal val FIRST = SessionId("01ARZ3NDEKTSV4RRFFQ69G5FAV")
internal val SECOND = SessionId("01BX5ZZKBKACTAV9WEVGEMMVRZ")

/** The archive's two sibling sessions: one running a turn, one waiting for its user. */
internal fun twoSiblings(): List<Presence> =
    listOf(
        sibling(FIRST, PresenceStatus.ACTIVE, listOf("crates/cox-tui/src/state.rs", "plan.md")),
        sibling(SECOND, PresenceStatus.WAITING, emptyList()),
    )

private const val SIBLING_TURN = 3

private fun sibling(
    id: SessionId,
    status: PresenceStatus,
    touched: List<String>,
): Presence = Presence(id, pid = 0, cwd = "/w", project = "/w", status, SIBLING_TURN, touched, updated = 0)

/** `/agents`: one row per sibling session and background task, the rollout of one, and the status line's count. */
class AgentsTest {
    /** Name, preset, tier, cost, elapsed and state, one row each; a task's row has no session to open. */
    @Test
    fun agentsOverlayListsOneRowPerCard() {
        val state = fresh()
        update(state, Msg.Agents(twoSiblings()))
        update(state, Msg.Session(Event.TaskCreated(TaskId.new(), "explore: find the flaky test", Tier.CHEAP)))
        repeat(7) { update(state, Msg.Tick) }
        typeLine(state, "/agents")
        val open = assertIs<Modal.Agents>(state.modal)
        assertEquals(0, open.selected)
        assertEquals(listOf(FIRST, SECOND, null), open.ids)
        val fixture = InstaSnapshot.fixture("it/it__agents__agents_overlay_lists_one_row_per_card.snap")
        assertEquals(fixture.body, open.rows.joinToString("\n"))
    }

    @Test
    fun agentsCommandSaysSoWhenAlone() {
        val state = fresh()
        typeLine(state, "/agents")
        assertNull(state.modal)
        assertEquals(Cell.Notice(cox.protocol.Level.INFO, "no live agents"), state.transcript.last())
    }

    /** `Enter` on a sibling asks for its rollout and keeps the list; the answer opens it read-only; `Esc` closes. */
    @Test
    fun agentsOverlayOpensTheSelectedRollout() {
        val state = fresh()
        update(state, Msg.Agents(twoSiblings()))
        typeLine(state, "/agents")
        assertEquals(listOf<Cmd>(Cmd.Fetch(Ask.Rollout(FIRST))), press(state, KeyCode.Named.Enter))
        assertIs<Modal.Agents>(state.modal)
        val said = Event.ItemStarted(ItemId.new(), ItemKind.UserMessage("hi from the sibling session", emptyList()))
        update(state, Msg.Rollout(listOf(said)))
        val open = assertIs<Modal.Transcript>(state.modal)
        assertEquals(listOf<Cell>(Cell.User("hi from the sibling session")), open.cells)
        press(state, KeyCode.Named.Esc)
        assertNull(state.modal)
    }

    /** `Up` and `Down` stop at the ends; `Enter` on a task's row asks for nothing. */
    @Test
    fun theSelectionMovesAndATaskRowOpensNothing() {
        val state = fresh()
        update(state, Msg.Agents(twoSiblings().take(1)))
        update(state, Msg.Session(Event.TaskCreated(TaskId.new(), "a task", Tier.CODE)))
        typeLine(state, "/agents")
        press(state, KeyCode.Named.Up)
        assertEquals(0, assertIs<Modal.Agents>(state.modal).selected)
        press(state, KeyCode.Named.Down)
        press(state, KeyCode.Named.Down)
        val open = assertIs<Modal.Agents>(state.modal)
        assertEquals(1, open.selected)
        assertTrue(open.rows[1].startsWith("a task · preset - · tier code"), open.rows[1])
        assertEquals(emptyList(), press(state, KeyCode.Named.Enter))
        assertIs<Modal.Agents>(state.modal)
    }

    /** The rollout pages from its top and never above it. */
    @Test
    fun theRolloutPagesDownAndBackToTheTop() {
        val state = fresh()
        update(state, Msg.Rollout(emptyList()))
        press(state, KeyCode.Named.PageDown)
        assertEquals(PAGE_LINES, assertIs<Modal.Transcript>(state.modal).scroll)
        press(state, KeyCode.Named.PageUp)
        press(state, KeyCode.Named.PageUp)
        assertEquals(0, assertIs<Modal.Transcript>(state.modal).scroll)
    }

    /** Siblings are counted only when there are any, with `!` while one of them waits for its user. */
    @Test
    fun statusLineCountsAgentsAndFlagsOneWaiting() {
        val state = fresh()
        val alone = StatusLine.line(state).text
        assertTrue("agent" !in alone, alone)
        update(state, Msg.Agents(twoSiblings()))
        assertTrue("2 agents!" in StatusLine.line(state).text)
        update(state, Msg.Agents(twoSiblings().take(1)))
        val one = StatusLine.line(state).text
        assertTrue("1 agent" in one && '!' !in one, one)
        update(state, Msg.Agents(emptyList()))
        assertEquals(alone, StatusLine.line(state).text)
    }
}
