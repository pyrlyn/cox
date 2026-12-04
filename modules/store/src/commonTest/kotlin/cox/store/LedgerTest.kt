package cox.store

import cox.protocol.ArchivePut
import cox.protocol.CallId
import cox.protocol.CheckpointKind
import cox.protocol.CheckpointRow
import cox.protocol.Effort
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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LedgerTest {
    private val session = SessionId.new()

    private fun usageRow(
        inputTokens: Int,
        turn: Int = 1,
    ) = UsageRow(
        session = session,
        turn = turn,
        job = Job.Main,
        tier = Tier.CODE,
        provider = ProviderId.Anthropic,
        model = ModelId("claude-sonnet-5"),
        effort = Effort.HIGH,
        usage =
            Usage(
                inputTokens = inputTokens,
                outputTokens = OUTPUT_TOKENS,
                cacheReadTokens = 0,
                cacheWriteTokens = 0,
                estimated = false,
                costUsd = CALL_COST,
                latencyMs = LATENCY_MS,
            ),
    )

    /** Ported from `usage_insert_and_sum`: a finished turn counts itself and takes its cost from the ledger. */
    @Test
    fun aFinishedTurnTakesItsCostFromTheLedger() =
        withHome { home ->
            withStore(home) { store ->
                store.sessionCreate(sessionRow(session))
                store.usageInsert(usageRow(FIRST_INPUT))
                store.usageInsert(usageRow(SECOND_INPUT))
                assertEquals(
                    FIRST_INPUT + SECOND_INPUT,
                    store.usageLedger(session).sumOf { it.usage.usage.inputTokens },
                )

                store.rolloutAppend(session, Event.TurnDone(TurnId.new(), StopReason.EndTurn))
                val row = store.connection.use { it.sessionsQueries.byId(session.value).executeAsOne() }
                assertEquals(1L, row.turns)
                assertEquals(2 * CALL_COST, row.cost_usd)
            }
        }

    @Test
    fun ledgerRowsReadBackAsWritten() =
        withHome { home ->
            withStore(home) { store ->
                store.sessionCreate(sessionRow(session))
                val rows = listOf(usageRow(FIRST_INPUT, turn = 2), usageRow(SECOND_INPUT, turn = 1))
                rows.forEach { store.usageInsert(it) }
                assertEquals(rows, store.usageLedger(session).map { it.usage })
                assertEquals(rows.reversed(), store.usageForSession(session))
            }
        }

    /** Ported from `checkpoint_rows_round_trip_in_insertion_order`. */
    @Test
    fun checkpointRowsRoundTripInTheOrderWritten() =
        withHome { home ->
            withStore(home) { store ->
                val call = CallId.new()
                val archive =
                    store.put(
                        ArchivePut(session, call, "checkpoint", "/w/a.rs", "before".encodeToByteArray()),
                    )
                val rows =
                    listOf(
                        CheckpointRow(session, 1, call = null, path = "", kind = CheckpointKind.TURN, archive = null),
                        CheckpointRow(session, 1, call, "/w/a.rs", CheckpointKind.PRE, archive),
                    )
                rows.forEach { store.checkpointInsert(it) }
                store.checkpointInsert(rows[0].copy(session = SessionId.new()))
                val stored = store.checkpoints(session)
                assertEquals(rows, stored.map { it.row })
                // What the loop reads through the store interface is the same list.
                assertEquals(rows, store.checkpointList(session))
                assertTrue(stored.all { it.createdAt.startsWith("20") }, "$stored")
            }
        }

    private companion object {
        const val FIRST_INPUT = 100
        const val SECOND_INPUT = 250
        const val OUTPUT_TOKENS = 10
        const val CALL_COST = 0.01
        const val LATENCY_MS = 100L
    }
}
