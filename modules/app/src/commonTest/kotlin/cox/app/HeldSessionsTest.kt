package cox.app

import cox.protocol.SessionId
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The session bookkeeping of the archive's app-server tests (`crates/cox-app/tests/app.rs`), over sessions that fold
 * the texts they are sent: what the server does with a held session does not depend on what its timeline is.
 */
class HeldSessionsTest {
    /** Ported from `close_then_attach_streams_from_the_snapshot`. */
    @Test
    fun closeThenAttachStreamsFromTheSnapshot() =
        served(FakeApp()) {
            val session = open(1u)
            request(2u, sendCall(session, "one"))
            patched(session, "one")

            request(3u, Call.Close(session))
            val (closed, inOrder) = responseAndEnded(3u, session)
            assertEquals(Outcome.Ok(Reply.Closed), closed)
            assertTrue(inOrder, "`closed` comes before `ended`")

            // A turn while no client is attached still folds.
            request(4u, sendCall(session, "two"))
            assertEquals(Reply.Sent(null), reply(4u))
            request(5u, Call.Snapshot(session))
            val folded = assertIs<Reply.Snapshot>(reply(5u)).blocks
            assertEquals(listOf("one", "two").map(::JsonPrimitive), folded)

            request(6u, Call.Attach(session))
            assertEquals(Reply.Opened(session, folded, FakeLive().warnings), reply(6u))

            // The stream runs again, from the snapshot on: nothing it already holds comes twice.
            request(7u, sendCall(session, "three"))
            assertEquals(listOf(JsonPrimitive("three")), firstPatches(session))
        }

    /** Ported from `open_of_an_open_session_attaches_instead_of_a_second_core`. */
    @Test
    fun openOfAnOpenSessionAttachesInsteadOfASecondCore() {
        val app = FakeApp()
        served(app) {
            val session = open(1u)
            request(2u, sendCall(session, "one"))
            patched(session, "one")
            request(3u, openCall(session))
            val again = assertIs<Reply.Opened>(reply(3u))
            assertEquals(session, again.session)
            assertEquals(listOf(JsonPrimitive("one")), again.blocks)
            assertEquals(1, app.opened.size, "a second open would build a second session")
            request(4u, sendCall(session, "two"))
            patched(session, "two")
        }
    }

    /** Ported from `end_ends_the_session`. */
    @Test
    fun endEndsTheSession() {
        val app = FakeApp()
        served(app) {
            val session = open(1u)
            request(2u, Call.End(session))
            assertEquals(Outcome.Ok(Reply.Closed), responseAndEnded(2u, session).first)
            assertTrue(app.opened.single().ended)
            for ((id, call) in listOf(3uL to Call.Snapshot(session), 4uL to Call.Attach(session))) {
                request(id, call)
                assertEquals(Outcome.Err("session $session is not open here"), response(id))
            }

            // Detached first: nothing streams, so `ended` is still sent.
            val other = open(5u)
            request(6u, Call.Close(other))
            responseAndEnded(6u, other)
            request(7u, Call.End(other))
            assertEquals(Outcome.Ok(Reply.Closed), responseAndEnded(7u, other).first)
        }
    }

    /** Ported from `a_worker_refuses_a_second_session`. */
    @Test
    fun aWorkerRefusesASecondSession() =
        served(FakeApp(), ServeMode.WORKER) {
            val session = open(1u)
            request(2u, openCall())
            val refused = assertIs<Outcome.Err>(response(2u))
            assertTrue("one session" in refused.message, refused.message)

            // Resuming the held id attaches; it is the same session, not a second.
            open(3u, resume = session)
            request(4u, Call.Snapshot(session))
            assertIs<Reply.Snapshot>(reply(4u))
        }

    /** Ported from `eof_ends_every_session`, over the sessions themselves rather than a shell one of them detached. */
    @Test
    fun eofEndsEverySession() {
        val app = FakeApp()
        served(app) {
            open(1u)
            val closed = open(2u)
            request(3u, Call.Close(closed))
            responseAndEnded(3u, closed)
        }
        assertEquals(listOf(true, true), app.opened.map { it.ended })
    }

    @Test
    fun aForkedChildIsHeldAndStreamed() =
        served(FakeApp()) {
            val session = open(1u)
            request(2u, sendCall(session, FORK))
            val child = assertIs<Reply.Sent>(reply(2u)).child
            requireNotNull(child)
            request(3u, sendCall(child, "in the child"))
            patched(child, "in the child")
        }

    @Test
    fun aCallOnASessionNotHeldHereFails() =
        served(FakeApp()) {
            val stranger = SessionId.new()
            request(1u, Call.Plan(stranger))
            assertEquals(Outcome.Err("session $stranger is not open here"), response(1u))
            // `close` of a session nobody streams answers as the archive did: closed, and no `ended`.
            request(2u, Call.Close(stranger))
            assertEquals(Outcome.Ok(Reply.Closed), response(2u))
        }
}

/** The next patch batch of [session]. */
private suspend fun Client.firstPatches(session: SessionId): List<JsonElement> {
    while (true) {
        val event = (next() as? Line.Notification)?.event
        if (event is ServerEvent.Patches && event.session == session) return event.patches
    }
}
