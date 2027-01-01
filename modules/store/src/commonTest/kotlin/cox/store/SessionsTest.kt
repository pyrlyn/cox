package cox.store

import cox.protocol.Event
import cox.protocol.SessionId
import cox.protocol.StoreError
import cox.store.testkit.sessionRow
import cox.store.testkit.withHome
import cox.store.testkit.withStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SessionsTest {
    /** Ported from `latest_session_for_cwd_excludes_other_directories`. */
    @Test
    fun theLatestSessionIsTheNewestInThatFolder() =
        withHome { home ->
            withStore(home) { store ->
                val (older, elsewhere, newer) = List(3) { SessionId.new() }
                store.sessionCreate(sessionRow(older, cwd = CWD))
                store.sessionCreate(sessionRow(elsewhere, cwd = "/elsewhere"))
                store.sessionCreate(sessionRow(newer, cwd = CWD))
                assertEquals(newer, store.latestSessionFor(CWD))
                assertEquals(StoreError.NotFound, runCatchingStore { store.latestSessionFor("/nowhere") })
            }
        }

    @Test
    fun aSubagentsSessionIsNeverTheLatestButAForkIs() =
        withHome { home ->
            withStore(home) { store ->
                val (parent, fork, subagent) = List(3) { SessionId.new() }
                store.sessionCreate(sessionRow(parent, cwd = CWD))
                store.sessionCreate(sessionRow(fork, cwd = CWD).copy(parentId = parent))
                store.sessionCreate(sessionRow(subagent, cwd = CWD).copy(parentId = fork, subagent = "explore-1"))
                assertEquals(fork, store.latestSessionFor(CWD))
                assertEquals(listOf(subagent), store.children(fork))
            }
        }

    /** Ported from `a_user_rename_survives_a_later_generated_title` (T37.22.9). */
    @Test
    fun aUserRenameSurvivesALaterGeneratedTitle() =
        withHome { home ->
            withStore(home) { store ->
                val id = SessionId.new()
                store.sessionCreate(sessionRow(id))
                store.rolloutAppend(id, Event.TitleSet("Mine", byUser = true))
                store.rolloutAppend(id, Event.TitleSet("Fix the ledger", byUser = false))
                assertEquals("Mine", store.title(id))
            }
        }

    /** Ported from `session_title_round_trips_and_keeps_a_user_title` (A113). */
    @Test
    fun aGeneratedTitleLandsUnlessTheUserRenamed() =
        withHome { home ->
            withStore(home) { store ->
                val (auto, renamed) = List(2) { SessionId.new() }
                store.sessionCreate(sessionRow(auto))
                store.sessionCreate(sessionRow(renamed))
                val generated = Event.TitleSet("Fix the ledger")
                store.rolloutAppend(auto, generated)
                assertTrue(store.setTitle(renamed, "Mine", TitleSource.USER))
                store.rolloutAppend(renamed, generated)
                assertFalse(store.setTitle(renamed, "Again", TitleSource.AUTO))
                assertEquals("Fix the ledger", store.title(auto))
                assertEquals("Mine", store.title(renamed))
            }
        }

    /** Ported from `sessions_agent_column_round_trips` (T52.6): the agent survives a reopen. */
    @Test
    fun theExternalAgentRoundTrips() =
        withHome { home ->
            val (agent, cox) = List(2) { SessionId.new() }
            val row = SessionAgent("claude", "acp-7")
            withStore(home) { store ->
                store.sessionCreate(sessionRow(agent))
                store.sessionCreate(sessionRow(cox))
                store.setSessionAgent(agent, row)
            }
            withStore(home) { store ->
                assertEquals(row, store.sessionAgent(agent))
                assertNull(store.sessionAgent(cox))
                assertNull(store.sessionAgent(SessionId.new()))
            }
        }

    private suspend fun SqliteStore.title(id: SessionId): String? =
        connection.use {
            it.sessionsQueries
                .byId(id.value)
                .executeAsOne()
                .title
        }

    private companion object {
        const val CWD = "/workspace/cox"
    }
}
