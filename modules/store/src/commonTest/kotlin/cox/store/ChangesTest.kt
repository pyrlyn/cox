package cox.store

import cox.protocol.Event
import cox.protocol.Job
import cox.protocol.ModelId
import cox.protocol.ProviderId
import cox.protocol.SessionId
import cox.protocol.StopReason
import cox.protocol.Tier
import cox.protocol.TurnId
import cox.protocol.Usage
import cox.protocol.UsageRow
import cox.store.testkit.sessionRow
import cox.store.testkit.withHome
import cox.store.testkit.withStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.io.files.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A second store on the same home is a second connection: to SQLite's locks and to `data_version` it is what
 * another process is, which the archive tested by running a second process.
 */
class ChangesTest {
    /** Writes [sessions] sessions of [turns] ledger rows each, closing every turn so the session counters run too. */
    private suspend fun write(
        home: Path,
        sessions: Int,
        turns: Int,
    ) = withStore(home) { store ->
        repeat(sessions) {
            val id = SessionId.new()
            store.sessionCreate(sessionRow(id, cwd = "/tmp/work"))
            for (turn in 1..turns) {
                val usage = Usage(INPUT, 1, 0, 0, estimated = false, costUsd = TURN_COST, latencyMs = 1)
                store.usageInsert(
                    UsageRow(id, turn, Job.Main, Tier.CODE, ProviderId.Anthropic, ModelId("m"), null, usage),
                )
                store.rolloutAppend(id, Event.TurnDone(TurnId.new(), StopReason.EndTurn))
            }
        }
    }

    /** Ported from `concurrent_writers_never_fail_busy` (T37.35): two writers open a fresh file at once. */
    @Test
    fun concurrentWritersNeverFailBusy() =
        withHome { home ->
            withContext(Dispatchers.Default) {
                coroutineScope { List(2) { async { write(home, SESSIONS, TURNS) } }.awaitAll() }
            }
            withStore(home) { store ->
                val sessions = store.recentSessions(LIST_LIMIT)
                assertEquals(2 * SESSIONS, sessions.size, "every session landed")
                for (info in sessions) {
                    assertEquals(TURNS, store.usageLedger(SessionId(info.id)).size, "every ledger row landed")
                    assertEquals(TURNS.toLong(), info.turns, "every turn counted")
                    assertEquals(TURNS * TURN_COST, info.costUsd, COST_TOLERANCE, "the cost is the ledger's")
                }
            }
        }

    /** Ported from `change_feed_sees_other_process_commit` (T37.35). */
    @Test
    fun theFeedSeesAnotherWritersCommitOnce() =
        withHome { home ->
            withStore(home) { store ->
                val token = store.changeToken()
                assertFalse(store.changes(token), "nothing yet")
                write(home, 1, 1)
                assertTrue(store.changes(token), "sees the commit")
                assertFalse(store.changes(token), "reported once")
                store.sessionCreate(sessionRow(SessionId.new()))
                assertFalse(store.changes(token), "its own commits are not another writer's")
            }
        }

    private companion object {
        const val SESSIONS = 5
        const val TURNS = 100
        const val INPUT = 10
        const val TURN_COST = 0.25
        const val LIST_LIMIT = 100
        const val COST_TOLERANCE = 1e-9
    }
}
