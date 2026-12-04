package cox.app

import cox.protocol.SessionId
import cox.store.SessionAgent
import cox.store.SqliteStore
import cox.store.setSessionAgent
import cox.store.testkit.sessionRow
import cox.store.testkit.withHome
import cox.store.testkit.withStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The workspace calls over a scratch store, and the app that serves them. */
class WorkspaceTest {
    // Everything under /w/a is one checkout; anything else is its own project.
    private val projectOf = { cwd: String -> if (cwd.startsWith(CHECKOUT)) CHECKOUT else cwd }

    /** Three sessions, oldest first: one in /w/b, then two in the checkout. */
    private suspend fun seed(store: SqliteStore): List<SessionId> =
        listOf("/w/b", "$CHECKOUT/x", "$CHECKOUT/y").map { cwd ->
            SessionId.new().also { store.sessionCreate(sessionRow(it, cwd)) }
        }

    @Test
    fun projectsGroupTheRecentSessionsByProjectNewestFirst() =
        withHome { home ->
            withStore(home) { store ->
                seed(store)
                val projects = Workspace(store, projectOf).projects(LIMIT)
                assertEquals(listOf(CHECKOUT to 2L, "/w/b" to 1L), projects.map { it.root to it.sessions })
                assertEquals(listOf("a", "b"), projects.map { it.name })
            }
        }

    @Test
    fun sessionsAreTheProjectsOwnWithTheirAgent() =
        withHome { home ->
            withStore(home) { store ->
                val (_, x, y) = seed(store)
                store.setSessionAgent(x, SessionAgent("gemini", null))
                val rows = Workspace(store, projectOf).sessions(CHECKOUT, LIMIT)
                assertEquals(listOf(y.value, x.value), rows.map { it.info.id })
                assertEquals(listOf(null, "gemini"), rows.map { it.agent })
                assertTrue(rows.all { it.heldBy == null && it.bestOf == null })
                assertEquals(emptyList(), Workspace(store, projectOf).sessions("C:\\srv\\app", LIMIT))
            }
        }

    @Test
    fun searchDropsAHitWhoseSessionIsGone() =
        withHome { home ->
            withStore(home) { store ->
                val (b, _, _) = seed(store)
                store.rolloutIndex(b, TURN, "retry the flaky upload")
                store.rolloutIndex(SessionId.new(), TURN, "retry from a deleted session")
                val hits = Workspace(store, projectOf).search("retry", LIMIT)
                assertEquals(listOf(b.value to TURN.toLong()), hits.map { it.session.id to it.turn })
            }
        }

    /** Ported from `app_server_never_answers_a_secret`: the host has none to give, and the open fails. */
    @Test
    fun theAppServerNeverAnswersASecret() =
        withHome { home ->
            withStore(home) { store ->
                val (host, events) = ServerHost.channel()
                assertNull(host.secret("anthropic"))
                val app = App(host, Workspace(store, projectOf), testHost)
                val client = Client()
                client.request(1u, openCall())
                client.request(2u, Call.Projects(LIMIT))
                client.toServer.close()
                serve(app, ServeMode.CLIENT, events, client.streams)
                assertIs<Outcome.Err>(client.response(1u))
                assertEquals(Reply.Projects(emptyList()), client.reply(2u))
            }
        }

    private companion object {
        const val CHECKOUT = "/w/a"
        const val LIMIT = 10L
        const val TURN = 3
    }
}
