package cox.app

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * Lines waiting for the writer. A stalled client fills it; then each session's pump waits and its controller
 * coalesces instead, so a stalled client costs memory per changed block and never delays a turn.
 */
private const val OUT_QUEUE = 64

/** Who is on the other end of the stream. */
public enum class ServeMode {
    /** A person's app: any number of sessions. */
    CLIENT,

    /** A supervisor's child: one session, and the supervisor already loaded the login environment. */
    WORKER,
}

/** The client's stream: [read] gives the next line without its `\n` (null at its end), [write] one encoded line. */
public class ServerStreams(
    public val read: suspend () -> String?,
    public val write: suspend (String) -> Unit,
)

/**
 * `cox app-server --stdio`: serves [streams]' requests until the input ends, then ends every session and flushes what
 * the client has not read yet. Nothing but protocol lines is written. A session outlives its stream: `close` stops
 * the pump, `attach` starts a new one from the snapshot, and only `end` (or the input ending) stops the session, so
 * nothing a turn detached outlives the server. A failed write ends serving with its error.
 */
public suspend fun serve(
    app: AppCore,
    mode: ServeMode,
    events: ReceiveChannel<ServerEvent>,
    streams: ServerStreams,
): Unit =
    coroutineScope {
        val out = Channel<Line>(OUT_QUEUE)
        val writer = launch { for (line in out) streams.write(encode(line)) }
        val held = Held(out, this)
        val calls = Calls(app, mode, held)
        held.forward(events)
        try {
            var text = streams.read()
            while (text != null) {
                if (text.isNotBlank()) {
                    val (id, outcome) = calls.respond(text)
                    out.send(Line.Response(WIRE_VERSION, id, outcome))
                    // After the response, so the client knows the session before its first patch, and sees `closed`
                    // before `ended`.
                    held.settle()
                }
                text = streams.read()
            }
        } finally {
            held.stop()
            out.close()
        }
        writer.join()
    }
