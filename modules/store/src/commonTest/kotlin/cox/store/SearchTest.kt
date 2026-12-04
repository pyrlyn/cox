package cox.store

import cox.protocol.ArchivePut
import cox.protocol.CallId
import cox.protocol.SessionId
import cox.protocol.StoreError
import cox.store.testkit.sessionRow
import cox.store.testkit.withHome
import cox.store.testkit.withStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SearchTest {
    /** Ported from `user_prompts_are_each_turns_first_text_newest_first` (T25.8). */
    @Test
    fun userPromptsAreEachTurnsFirstTextNewestFirst() =
        withHome { home ->
            withStore(home) { store ->
                val (a, b) = List(2) { SessionId.new() }
                val texts =
                    listOf(
                        Triple(a, 0, "summary before any turn"),
                        Triple(a, 1, "add a cache"),
                        Triple(a, 1, "the reply of the assistant"),
                        Triple(b, 1, "fix the login bug"),
                        Triple(a, 2, "now test it"),
                    )
                texts.forEach { (session, turn, text) -> store.rolloutIndex(session, turn, text) }
                val prompts = store.userPrompts(LIMIT).map { (it.session == a.value) to it.text }
                assertEquals(
                    listOf(true to "now test it", false to "fix the login bug", true to "add a cache"),
                    prompts,
                )
            }
        }

    @Test
    fun rolloutSearchFindsTheTurnWithAnExcerpt() =
        withHome { home ->
            withStore(home) { store ->
                val session = SessionId.new()
                store.rolloutIndex(session, 3, "the quick brown fox")
                store.rolloutIndex(session, 4, "   ")
                val hit = store.rolloutSearch("brown", LIMIT).single()
                assertEquals(RolloutHit(session.value, 3, "the quick brown fox"), hit)
            }
        }

    /** Query syntax in user input is searched for literally, never parsed or failed on. */
    @Test
    fun searchInputIsLiteral() =
        withHome { home ->
            withStore(home) { store ->
                store.rolloutIndex(SessionId.new(), 1, "a no-such-term here")
                assertEquals(1, store.rolloutSearch("no-such-term", LIMIT).size)
                for (odd in listOf("text:fox", "\"", "AND", "fox*", "(")) {
                    assertTrue(store.rolloutSearch(odd, LIMIT).isEmpty(), odd)
                }
                assertTrue(store.rolloutSearch("   ", LIMIT).isEmpty())
            }
        }

    @Test
    fun sanitizeQuotesEveryTerm() {
        assertEquals("\"a\" \"b\"\"c\"", sanitizeMatch("  a\tb\"c "))
        assertEquals("", sanitizeMatch(" "))
    }

    @Test
    fun sessionInfoAndTheRecentList() =
        withHome { home ->
            withStore(home) { store ->
                val (older, newer) = List(2) { SessionId.new() }
                store.sessionCreate(sessionRow(older, cwd = "/w"))
                store.sessionCreate(sessionRow(newer, cwd = "/w"))
                val info = store.sessionInfo(older)
                assertEquals(SessionInfo(older.value, null, "/w", info.createdAt, info.createdAt, 0, 0.0, null), info)
                assertEquals(listOf(newer.value, older.value), store.recentSessions(LIMIT).map { it.id })
                assertEquals(StoreError.NotFound, runCatchingStore { store.sessionInfo(SessionId.new()) })
            }
        }

    /** The archived bytes per tool behind `cox stats`, for one session or the whole archive. */
    @Test
    fun topToolsAreByArchivedBytes() =
        withHome { home ->
            withStore(home) { store ->
                val (one, two) = List(2) { SessionId.new() }
                for ((session, tool, size) in listOf(
                    Triple(one, "read", 10),
                    Triple(one, "bash", 30),
                    Triple(two, "read", 40),
                )) {
                    store.put(ArchivePut(session, CallId.new(), tool, null, ByteArray(size)))
                }
                assertEquals(listOf(ToolBytes("read", 50, 2), ToolBytes("bash", 30, 1)), store.topTools(null, LIMIT))
                assertEquals(listOf(ToolBytes("bash", 30, 1), ToolBytes("read", 10, 1)), store.topTools(one, LIMIT))
            }
        }

    private companion object {
        const val LIMIT = 10
    }
}
