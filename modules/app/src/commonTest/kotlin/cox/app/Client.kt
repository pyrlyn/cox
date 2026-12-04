package cox.app

import cox.protocol.SessionId
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** The client's end of an in-memory stream to [serve]: what it writes, and every line it got back so far. */
internal class Client {
    val toServer = Channel<String>(Channel.UNLIMITED)
    val fromServer = Channel<String>(Channel.UNLIMITED)

    /** Everything the server wrote, as written. */
    val written = mutableListOf<String>()

    val streams =
        ServerStreams(
            read = { toServer.receiveCatching().getOrNull() },
            write = { text ->
                written += text
                fromServer.send(text)
            },
        )

    suspend fun request(
        id: ULong,
        call: Call,
    ) {
        toServer.send(encode(Line.Request(WIRE_VERSION, id, call)).removeSuffix("\n"))
    }

    suspend fun next(): Line = decode(fromServer.receive())

    /** Reads past notifications to the response to [id]. */
    suspend fun response(id: ULong): Outcome {
        while (true) {
            val line = next()
            if (line is Line.Response && line.id == id) return line.outcome
        }
    }

    suspend fun reply(id: ULong): Reply = assertIs<Outcome.Ok>(response(id)).reply

    /** Opens a session (or [resume]'s) over the wire as request [id] and returns it. */
    suspend fun open(
        id: ULong,
        resume: SessionId? = null,
    ): SessionId {
        request(id, openCall(resume))
        val session = assertIs<Reply.Opened>(reply(id)).session
        if (resume != null) assertEquals(resume, session)
        return session
    }

    /** Reads until a patch batch of [session] carries [text]. */
    suspend fun patched(
        session: SessionId,
        text: String,
    ) {
        while (true) {
            val event = (next() as? Line.Notification)?.event as? ServerEvent.Patches ?: continue
            if (event.session == session && JsonPrimitive(text) in event.patches) return
        }
    }

    /**
     * Reads until both the response to [id] and `ended` for [session] came, in either order; the outcome and whether
     * the response came first.
     */
    suspend fun responseAndEnded(
        id: ULong,
        session: SessionId,
    ): Pair<Outcome, Boolean> {
        var outcome: Outcome? = null
        var responseFirst = false
        var ended = false
        while (outcome == null || !ended) {
            when (val line = next()) {
                is Line.Response -> if (line.id == id) outcome = line.outcome.also { responseFirst = !ended }
                is Line.Notification -> ended = ended || line.event == ServerEvent.Ended(session)
                is Line.Request -> Unit
            }
        }
        return outcome to responseFirst
    }
}

internal fun openCall(resume: SessionId? = null): Call = Call.Open("/work/project", resume, "base16-ocean.dark")

internal fun sendCall(
    session: SessionId,
    text: String,
): Call = Call.Send(session, JsonPrimitive(text))

/** Serves [app] to a [Client] running [script]; the input ends after it, and the test waits for serving to end. */
internal fun served(
    app: AppCore,
    mode: ServeMode = ServeMode.CLIENT,
    events: ReceiveChannel<ServerEvent> = Channel(),
    script: suspend Client.() -> Unit,
): TestResult =
    runTest {
        val client = Client()
        val server = launch { serve(app, mode, events, client.streams) }
        client.script()
        client.toServer.close()
        server.join()
    }
