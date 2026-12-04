package cox.memory

import cox.protocol.StoreError
import cox.protocol.StoreException
import cox.store.MemoryHit
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Ported from the archive's `memory_extract` tests, plus the dedup the archive ran inside the session. */
class ExtractTest {
    @Test
    fun similarityScoresTrigrams() {
        assertEquals(1.0, similarity("", ""))
        assertEquals(0.0, similarity("abc", ""))
        assertEquals(1.0, similarity("login goes through auth", "login goes through auth"))
        val near =
            similarity(
                "login goes through the auth module with session cookies attached",
                "login goes through the auth module with session tokens attached",
            )
        assertTrue(near > DEDUP_SIMILARITY, "near duplicate: $near")
        val far = similarity("login goes through auth", "widgets render on canvas")
        assertTrue(far < 0.3, "unrelated: $far")
    }

    @Test
    fun theAnswerParsesIntoValidCandidatesOnly() {
        val parsed =
            parseCandidates(
                """[{"name": "auth-flow", "type": "decision", "body": "Use auth.rs."},
                    {"name": "BAD NAME", "body": "skipped"},
                    {"name": "empty", "body": "  "},
                    {"nope": true}]""",
            )
        assertEquals(listOf(Candidate("auth-flow", "decision", "Use auth.rs.")), parsed)
        assertEquals(listOf(Candidate("plain", "fact", "x")), parseCandidates("""[{"name": "plain", "body": "x"}]"""))
        assertTrue(parseCandidates("not json").isEmpty())
        assertTrue(parseCandidates("{}").isEmpty())
    }

    @Test
    fun aCandidateTheStoreAlreadySaysIsKnown() =
        runTest {
            val body = "login goes through the auth module with session cookies attached"
            val stored = MemoryHit("auth", "auth.md", "login goes through the auth module with session tokens attached")
            val asked = ArrayList<String>()
            val known =
                alreadyKnown(Candidate("auth-flow", "fact", body)) { query, _ ->
                    asked += query
                    listOf(stored)
                }
            assertTrue(known)
            assertEquals(listOf("auth flow"), asked, "the first query that finds it ends the search")

            assertFalse(
                alreadyKnown(Candidate("widgets", "fact", "widgets render on canvas")) { _, _ -> listOf(stored) },
            )
            val broken =
                alreadyKnown(Candidate("auth-flow", "fact", body)) { _, _ -> throw StoreException(StoreError.Open) }
            assertFalse(broken, "a failed search is no hit")
        }
}
