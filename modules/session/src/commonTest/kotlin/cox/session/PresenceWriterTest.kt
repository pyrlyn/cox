package cox.session

import cox.protocol.CallId
import cox.protocol.DecidedBy
import cox.protocol.Decision
import cox.protocol.Event
import cox.protocol.Job
import cox.protocol.ModelId
import cox.protocol.PresenceStatus
import cox.protocol.Risk
import cox.protocol.SessionId
import cox.protocol.StopReason
import cox.protocol.Tier
import cox.protocol.ToolCall
import cox.protocol.ToolResult
import cox.protocol.TurnId
import cox.protocol.Why
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

private const val START = 1_000L
private const val LATER = 1_030L

/** One session's record following what it records, as the archive's presence hook followed the hook events. */
class PresenceWriterTest {
    private val files = FakePresenceFiles()
    private val clock = TestClock(START)
    private val writer = PresenceWriter(PresenceParts(TEST_PID, { files }, clock), files, "/w/sub", "/w")
    private val me = SessionId.new()
    private val turn = TurnId.new()

    private fun call(
        name: String,
        path: String?,
    ): ToolCall {
        val input = buildJsonObject { if (path != null) put("path", path) else put("command", "ls") }
        return ToolCall(CallId.new(), name, input, Risk.WRITE, path.orEmpty())
    }

    private fun ran(
        call: ToolCall,
        ok: Boolean = true,
    ) {
        writer.see(me, Event.ToolCallRequested(call))
        writer.see(me, Event.ToolCallDone(call.id, ToolResult(ok = ok, visible = "", bytes = 0, durationMs = 0)))
    }

    private fun record() = assertNotNull(files.record(me))

    @Test
    fun theRecordFollowsTheTurnItsToolsAndItsApprovalsAndGoesAtTheEnd() {
        writer.begin(me)
        assertEquals(PresenceStatus.IDLE to 0, record().status to record().turn)
        assertEquals(Triple(TEST_PID, "/w/sub", "/w"), Triple(record().pid, record().cwd, record().project))
        clock.seconds = LATER
        writer.see(me, Event.TurnStarted(turn, 1, Job.Main, Tier.CODE, ModelId("m")))
        assertEquals(Triple(PresenceStatus.ACTIVE, 1, LATER), Triple(record().status, record().turn, record().updated))
        ran(call("edit", "src/a.rs"))
        ran(call("bash", null))
        ran(call("write", "src/b.rs"))
        ran(call("edit", "src/c.rs"), ok = false)
        ran(call("edit", "src/a.rs"))
        assertEquals(listOf("src/b.rs", "src/a.rs"), record().touched)
        val asked = call("bash", null)
        writer.see(me, Event.ApprovalRequired(asked, Why.RuleAsk("Bash(*)")))
        assertEquals(PresenceStatus.WAITING, record().status)
        writer.see(me, Event.ApprovalDecided(asked.id, Decision.Allow, DecidedBy.USER))
        assertEquals(PresenceStatus.ACTIVE, record().status)
        writer.see(me, Event.TurnDone(turn, StopReason.EndTurn))
        assertEquals(PresenceStatus.IDLE, record().status)
        writer.end()
        assertNull(files.record(me))
    }

    @Test
    fun anotherSessionsEventsAndAnythingBeforeTheStartLeaveTheRecordAlone() {
        val started = Event.TurnStarted(turn, 1, Job.Main, Tier.CODE, ModelId("m"))
        writer.see(me, started)
        assertEquals(emptyMap(), files.files.toMap())
        writer.begin(me)
        // A subagent records into the same store under its own id.
        writer.see(SessionId.new(), started)
        assertEquals(0, record().turn)
    }

    @Test
    fun theOthersAreThoseOfTheSameProjectButMe() {
        assertEquals(emptyList(), writer.others())
        val peer = SessionId.new()
        files.put(peerRecord(peer, "/w", START))
        files.put(peerRecord(SessionId.new(), "/elsewhere", START))
        writer.begin(me)
        assertEquals(listOf(peer), writer.others().map { it.session })
    }
}
