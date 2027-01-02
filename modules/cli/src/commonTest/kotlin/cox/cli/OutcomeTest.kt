package cox.cli

import cox.protocol.CallId
import cox.protocol.CoreError
import cox.protocol.DecidedBy
import cox.protocol.Decision
import cox.protocol.Event
import cox.protocol.ItemId
import cox.protocol.ItemKind
import cox.protocol.SessionId
import cox.protocol.StopReason
import cox.protocol.TurnId
import cox.protocol.Usage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

private const val COST = 0.0001
private const val INPUT = 10
private const val OUTPUT = 3

class OutcomeTest {
    private val turn = TurnId.new()

    private fun Outcome.done(stop: StopReason): Outcome = apply { fold(Event.TurnDone(turn, stop)) }

    private fun Outcome.deny(): Outcome =
        apply { fold(Event.ApprovalDecided(CallId.new(), Decision.Deny("no"), DecidedBy.POLICY)) }

    @Test
    fun theExitCodeFollowsTheStop() {
        assertEquals(EXIT_OK, Outcome().done(StopReason.EndTurn).exitCode())
        assertEquals(EXIT_OK, Outcome().done(StopReason.MaxTurns).exitCode())
        assertEquals(EXIT_FAILURE, Outcome().exitCode(), "a turn that never ended failed")
        assertEquals(EXIT_FAILURE, Outcome().done(StopReason.Error).exitCode())
        assertEquals(EXIT_DENIED, Outcome().done(StopReason.Refusal("no")).exitCode())
        assertEquals(EXIT_BUDGET, Outcome().done(StopReason.Budget).exitCode())
        assertEquals(EXIT_INTERRUPTED, Outcome().done(StopReason.Interrupted).exitCode())
    }

    @Test
    fun aDeniedCallMakesACleanEndADenial() {
        assertEquals(EXIT_DENIED, Outcome().deny().done(StopReason.EndTurn).exitCode())
        assertEquals(EXIT_DENIED, Outcome().deny().done(StopReason.MaxTurns).exitCode())
        // A stop that is already not clean keeps its own code.
        assertEquals(EXIT_BUDGET, Outcome().deny().done(StopReason.Budget).exitCode())
    }

    @Test
    fun aFatalErrorFailsWhateverTheStop() {
        val outcome = Outcome().done(StopReason.EndTurn)
        outcome.fold(Event.Error(CoreError.Interrupted, fatal = false))
        assertEquals(EXIT_OK, outcome.exitCode())
        outcome.fold(Event.Error(CoreError.Interrupted, fatal = true))
        assertEquals(EXIT_FAILURE, outcome.exitCode())
    }

    @Test
    fun everyExitButZeroHasAReason() {
        assertNull(Outcome().done(StopReason.EndTurn).failure())
        assertNull(Outcome().done(StopReason.MaxTurns).failure())
        assertEquals("the run ended without a result", Outcome().failure())
        assertEquals("the run ended without a result", Outcome().done(StopReason.Error).failure())
        assertEquals("refused: no", Outcome().done(StopReason.Refusal("no")).failure())
        assertEquals("budget cap reached", Outcome().done(StopReason.Budget).failure())
        assertEquals("interrupted", Outcome().done(StopReason.Interrupted).failure())
        assertEquals(
            "2 tool calls denied",
            Outcome()
                .deny()
                .deny()
                .done(StopReason.EndTurn)
                .failure(),
        )
        // A stop that is already not clean is the reason, not the denial before it.
        assertEquals("budget cap reached", Outcome().deny().done(StopReason.Budget).failure())
    }

    @Test
    fun theLastErrorIsTheReasonOnlyWhenItFailedTheRun() {
        val outcome = Outcome()
        outcome.fold(Event.Error(CoreError.Config("tiers", "first"), fatal = false))
        outcome.fold(Event.Error(CoreError.Config("tiers", "last"), fatal = false))
        assertEquals(2, outcome.errors.size)
        assertNull(outcome.done(StopReason.EndTurn).failure(), "a run that got past its errors ended cleanly")
        assertEquals(CoreError.Config("tiers", "last").describe(), outcome.done(StopReason.Error).failure())
    }

    @Test
    fun theSummaryKeepsTheArchivesKeysAndNumbers() {
        val session = SessionId.new()
        val outcome = Outcome()
        outcome.fold(Event.SessionStarted(session, "digest", "/w"))
        repeat(2) { outcome.fold(Event.Usage(turn, Usage(INPUT, OUTPUT, 0, 0, true, COST, 0))) }
        outcome.done(StopReason.EndTurn)
        assertEquals(
            """{"session":"${session.value}","result":"","usage":{"input_tokens":20,"output_tokens":6,""" +
                """"cache_read_tokens":0,"cache_write_tokens":0},"cost_usd":0.0002,"turns":2,""" +
                """"stop":{"type":"end_turn"},"denied":0,"exit_code":0}""",
            outcome.summary().toString(),
        )
        assertEquals(
            outcome.summary().toString().removeSuffix("}") + ""","type":"result","is_error":false}""",
            outcome.resultLine().toString(),
        )
    }

    @Test
    fun anAssistantMessageBecomesTheResultAndTheAlias() {
        val session = SessionId.new()
        val item = ItemId.new()
        val outcome = Outcome()
        outcome.fold(Event.SessionStarted(session, "digest", "/w"))
        assertNull(outcome.fold(Event.ItemStarted(item, ItemKind.AssistantMessage("hel"))))
        assertNull(outcome.fold(Event.TextDelta(item, "lo")))
        val alias = outcome.fold(Event.ItemDone(item))
        assertEquals("hello", outcome.result)
        assertEquals(
            """{"type":"assistant","message":{"role":"assistant","content":[{"type":"text","text":"hello"}]},""" +
                """"session_id":"${session.value}"}""",
            alias.toString(),
        )
        // An item that was no assistant message ends without an alias.
        assertNull(outcome.fold(Event.ItemDone(ItemId.new())))
    }
}
