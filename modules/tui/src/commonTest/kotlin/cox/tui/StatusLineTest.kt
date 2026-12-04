package cox.tui

import cox.protocol.CallId
import cox.protocol.Effort
import cox.protocol.Event
import cox.protocol.Job
import cox.protocol.ModelId
import cox.protocol.PermissionMode
import cox.protocol.SandboxMode
import cox.protocol.StopReason
import cox.protocol.Tier
import cox.protocol.TurnId
import cox.protocol.Usage
import cox.render.Glyphs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** One finished turn on [model] that cost [cost] with [input] tokens in, as the archive's status tests sent it. */
internal fun finishedTurn(
    state: State,
    model: String,
    cost: Double,
    input: Int,
) {
    val turn = TurnId.new()
    listOf(
        Event.TurnStarted(turn, 1, Job.Main, Tier.CODE, ModelId(model)),
        Event.Usage(turn, Usage(input, 500, 0, 0, false, cost, 900)),
        Event.TurnDone(turn, StopReason.EndTurn),
    ).forEach { update(state, Msg.Session(it)) }
}

/** The archive's status row assertions on the whole row, before a surface fits it to a width. */
class StatusLineTest {
    private fun line(state: State) = StatusLine.line(state).text

    @Test
    fun afterTwoTurns() {
        val state = State(PermissionMode.PLAN, SandboxMode.WORKSPACE_WRITE, TEST_COLUMNS)
        finishedTurn(state, "claude-sonnet-5", 0.41, 60_000)
        finishedTurn(state, "claude-sonnet-5", 0.42, 82_000)
        assertEquals(InstaSnapshot.fixture("it/it__status__status_line_after_two_turns.snap").body, line(state))
    }

    /** While `ask_user`'s modal is open there is nothing to permission-check, so the mode slot names the question. */
    @Test
    fun showsQuestionInTheModeSlotWhileTheModalIsOpen() {
        val state = State(PermissionMode.PLAN, SandboxMode.WORKSPACE_WRITE, TEST_COLUMNS)
        update(state, Msg.Session(Event.QuestionAsked(CallId.new(), "which environment?")))
        assertTrue("[question]" in line(state), line(state))
    }

    /** `$` names the spend over the cap and warns past `warn_at`; the effort badge shows only for an override. */
    @Test
    fun costWarnsPastWarnAtAndBadgesEffort() {
        val state = fresh()
        finishedTurn(state, "claude-sonnet-5", 0.1, 10)
        val calm = line(state)
        assertTrue("$0.10/5" in calm, calm)
        assertFalse("effort:" in calm, calm)
        state.status.costUsd = 4.5
        val over = StatusLine.line(state)
        assertTrue("$4.50/5" in over.text, over.text)
        assertEquals(
            state.theme.warn,
            over.spans
                .first { '$' in it.text }
                .style.fg,
        )
        state.status.effort = Effort.XHIGH
        assertTrue("effort:xhigh" in line(state), line(state))
    }

    /** The `ctx` bar fills its cached share in the accent colour. */
    @Test
    fun ctxBarMarksTheCachedShareInAccent() {
        val state = fresh()
        finishedTurn(state, "claude-sonnet-5", 0.1, 10)
        state.status.cacheRatio = 0.6
        val bar = StatusLine.line(state).spans.filter { '▰' in it.text || '▱' in it.text }
        assertEquals(2, bar.size, "$bar")
        assertEquals("▰▰▰", bar[0].text)
        assertEquals(state.theme.accent, bar[0].style.fg)
        assertEquals(state.theme.text, bar[1].style.fg)
    }

    /** The git counts ride the mode slot at the end; the rest is the row without a repository. */
    @Test
    fun showsTheGitSegmentOnlyInsideARepository() {
        val state = fresh()
        finishedTurn(state, "claude-sonnet-5", 0.1, 10)
        val plain = line(state)
        update(state, Msg.Git(GitStatus("main", 12, 3)))
        val with = line(state)
        val g = state.glyphs
        val tail = "${g.sep} ${g.branch} main +12 ${g.minus}3 ${g.sep} [default]"
        assertTrue(with.endsWith(tail), with)
        val head = with.dropLast(tail.length).trimEnd()
        assertEquals(plain.trimStart().replace(" ${g.sep} [default]", ""), head)
        update(state, Msg.Git(null))
        assertEquals(plain, line(state))
    }

    /** An active `/loop` shows the time left until its next turn; nothing shows without one. */
    @Test
    fun showsTheLoopCountdown() {
        val state = fresh()
        finishedTurn(state, "claude-sonnet-5", 0.1, 10)
        state.status.cacheRatio = 0.6
        assertFalse('↻' in line(state), line(state))
        state.activeLoop = Loop("go", 3_000, state.tick + 2_520, 5.0, 0.0)
        assertTrue("↻ 4m12s" in line(state), line(state))
    }

    /** A worktree session shows `⧉ <name>` right after the branch; ASCII glyphs spell it out. */
    @Test
    fun namesTheWorktreeAfterTheBranch() {
        val state = State(PermissionMode.PLAN, SandboxMode.WORKSPACE_WRITE, TEST_COLUMNS)
        assertFalse('⧉' in line(state))
        state.git = GitStatus("t42", 1, 0)
        state.worktree = "t42"
        assertTrue(line(state).endsWith("· ⎇ t42 +1 −0 · ⧉ t42 · [plan]"), line(state))
        state.glyphs = Glyphs.ASCII
        assertTrue(line(state).endsWith("| # t42 +1 -0 | wt t42 | [plan]"), line(state))
    }

    @Test
    fun stateChangedFromTheCoreSetsModeAndEffort() {
        val state = fresh()
        state.status.effort = Effort.HIGH
        update(state, Msg.Session(Event.StateChanged(PermissionMode.PLAN, null)))
        assertEquals(PermissionMode.PLAN, state.mode)
        assertEquals(null, state.status.effort)
    }
}
