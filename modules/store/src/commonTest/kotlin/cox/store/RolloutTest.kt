package cox.store

import cox.protocol.Event
import cox.protocol.SessionId
import cox.protocol.StopReason
import cox.protocol.TurnId
import cox.store.testkit.readBytes
import cox.store.testkit.withHome
import cox.store.testkit.withStore
import cox.store.testkit.writeBytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RolloutTest {
    private val session = SessionId.new()

    private fun turnDone() = Event.TurnDone(TurnId.new(), StopReason.EndTurn)

    /** Ported from `append_and_read_round_trip`. */
    @Test
    fun appendedEventsReadBackInOrder() =
        withHome { home ->
            withStore(home) { store ->
                val events = listOf(Event.TitleSet("One"), turnDone())
                assertEquals(listOf(1L, 2L), events.map { store.rolloutAppend(session, it) })
                val read = store.rolloutRead(session)
                assertEquals(events, read.events)
                assertFalse(read.truncated)
            }
        }

    @Test
    fun aSessionWithNoRolloutReadsEmpty() =
        withHome { home ->
            withStore(home) { store -> assertTrue(store.rolloutRead(session).events.isEmpty()) }
        }

    /** Ported from `writer_resumes_seq_after_reopen`: line numbers keep rising across restarts. */
    @Test
    fun lineNumbersResumeAfterAReopen() =
        withHome { home ->
            withStore(home) { it.rolloutAppend(session, turnDone()) }
            withStore(home) { assertEquals(2L, it.rolloutAppend(session, turnDone())) }
        }

    /** Ported from `rollout_survives_truncated_tail`: a write a crash cut short is dropped, not fatal. */
    @Test
    fun aTruncatedTailIsDroppedOnRead() =
        withHome { home ->
            withStore(home) { store ->
                store.rolloutAppend(session, turnDone())
                truncate(store, TRUNCATED_BYTES)
                val read = store.rolloutRead(session)
                assertTrue(read.events.isEmpty())
                assertTrue(read.truncated)
            }
        }

    /**
     * The archive appended after a cut-short line, so the next line was glued to it and the damage moved from the
     * tail, where it is recoverable, into the middle, where it is not.
     */
    @Test
    fun anAppendAfterATruncatedTailKeepsTheRolloutReadable() =
        withHome { home ->
            val kept = Event.TitleSet("kept")
            withStore(home) { store ->
                store.rolloutAppend(session, kept)
                store.rolloutAppend(session, turnDone())
                truncate(store, TRUNCATED_BYTES)
            }
            val next = turnDone()
            withStore(home) { store ->
                assertEquals(2L, store.rolloutAppend(session, next))
                val read = store.rolloutRead(session)
                assertEquals(listOf(kept, next), read.events)
                assertFalse(read.truncated)
            }
        }

    private fun truncate(
        store: SqliteStore,
        bytes: Int,
    ) {
        val path = store.rolloutPath(session)
        val full = readBytes(path)
        writeBytes(path, full.copyOf(full.size - bytes))
    }

    private companion object {
        const val TRUNCATED_BYTES = 3
    }
}
