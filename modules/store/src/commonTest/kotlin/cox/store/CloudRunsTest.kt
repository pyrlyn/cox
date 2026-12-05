package cox.store

import cox.protocol.SessionId
import cox.protocol.StoreException
import cox.protocol.TaskId
import cox.store.testkit.withHome
import cox.store.testkit.withStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CloudRunsTest {
    private fun run(
        session: SessionId,
        id: String,
        terminal: Boolean,
    ) = CloudRun(
        backend = "cursor",
        runId = id,
        session = session,
        task = TaskId.new(),
        agentId = "bc-1",
        repository = "pyrlyn/cox",
        model = "composer-2",
        status = if (terminal) "FINISHED" else "RUNNING",
        terminal = terminal,
    )

    /** Ported from `cloud_run_round_trips`. */
    @Test
    fun aRunRoundTripsAndIsInsertedOnce() =
        withHome { home ->
            withStore(home) { store ->
                val runs = store.cloudRuns()
                val new = run(SessionId.new(), "run-1", terminal = false)
                runs.insert(new)

                assertEquals(new, runs.get("cursor", "run-1"))
                runs.setStatus("cursor", "run-1", "FINISHED", terminal = true)
                assertEquals(new.copy(status = "FINISHED", terminal = true), runs.get("cursor", "run-1"))
                runs.setStatus("cursor", "nope", "ERROR", terminal = true)
                assertNull(runs.get("cursor", "nope"))
                assertFailsWith<StoreException>("a run id is inserted once") { runs.insert(new) }
            }
        }

    /** Ported from `cloud_runs_lists_runs_not_yet_settled`. */
    @Test
    fun aSessionListsTheRunsItStillOwesSomething() =
        withHome { home ->
            withStore(home) { store ->
                val runs = store.cloudRuns()
                val mine = SessionId.new()
                runs.insert(run(mine, "live-1", terminal = false))
                runs.insert(run(mine, "done-1", terminal = true))
                runs.insert(run(mine, "live-2", terminal = false))
                runs.insert(run(SessionId.new(), "theirs", terminal = false))

                runs.markUsageRecorded("cursor", "done-1")
                assertEquals(listOf("live-1", "live-2"), runs.unsettled(mine).map { it.runId })
                runs.setStatus("cursor", "live-1", "CANCELLED", terminal = true)
                assertEquals(listOf("live-1", "live-2"), runs.unsettled(mine).map { it.runId }, "ended, no usage yet")
                runs.markUsageRecorded("cursor", "live-1")
                assertEquals(listOf("live-2"), runs.unsettled(mine).map { it.runId })
            }
        }

    /** Ported from `mark_usage_recorded_wins_once`. */
    @Test
    fun theUsageClaimIsWonOnce() =
        withHome { home ->
            withStore(home) { store ->
                val runs = store.cloudRuns()
                runs.insert(run(SessionId.new(), "run-1", terminal = true))

                assertTrue(runs.markUsageRecorded("cursor", "run-1"))
                assertFalse(runs.markUsageRecorded("cursor", "run-1"))
                assertFalse(runs.markUsageRecorded("cursor", "unknown"))
                assertEquals(true, runs.get("cursor", "run-1")?.usageRecorded)
            }
        }
}
