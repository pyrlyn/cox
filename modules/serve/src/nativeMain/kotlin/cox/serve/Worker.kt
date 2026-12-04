package cox.serve

import cox.app.Call
import cox.app.Line
import cox.app.Outcome
import cox.app.Reply
import cox.app.WIRE_VERSION
import cox.app.WireException
import cox.app.decode
import cox.app.encode
import cox.protocol.SessionId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import process.ChildOutput
import process.Command
import process.ExitStatus
import process.PipedChild
import process.ProcessException
import process.spawnPipes
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * The request id of the supervisor's own calls. A worker is a fresh process whose first request comes from the
 * supervisor, so no client id is in use yet; the router maps client ids around it.
 */
internal const val OWN_ID: ULong = 1u

/** How often a worker's exit is looked for, in milliseconds. */
private const val EXIT_POLL_MS = 50

private val EXIT_POLL = EXIT_POLL_MS.milliseconds

/** How long the reader may take to drain what an exited worker wrote before its pipes are closed. */
private val DRAIN = 1.seconds

private const val CHUNK = 4096

private const val NEWLINE = '\n'.code.toByte()

/** The worker's answer to `open`. */
internal sealed interface Opened {
    data class Session(
        val id: SessionId,
    ) : Opened

    data class Refused(
        val error: String,
    ) : Opened
}

/** The `open` request; [resume] reopens a session from its rollout. */
internal fun openLine(
    cwd: String,
    resume: SessionId?,
    theme: String,
): String = requestLine(Call.Open(cwd, resume, theme))

internal fun endLine(session: SessionId): String = requestLine(Call.End(session))

private fun requestLine(call: Call): String = encode(Line.Request(WIRE_VERSION, OWN_ID, call)).removeSuffix("\n")

/** The answer to the supervisor's own call, or null for any other line. */
internal fun opened(line: String): Opened? {
    val response =
        (
            try {
                decode(line)
            } catch (_: WireException) {
                null
            } as? Line.Response
        )?.takeIf { it.id == OWN_ID } ?: return null
    return when (val outcome = response.outcome) {
        is Outcome.Ok -> {
            (outcome.reply as? Reply.Opened)?.let { Opened.Session(it.session) }
                ?: Opened.Refused("the worker's reply names no session")
        }

        is Outcome.Err -> {
            Opened.Refused(outcome.message)
        }
    }
}

/**
 * One worker process: started with piped stdio, sent the few wire lines the supervisor itself sends (`open`, `end`),
 * its `open` reply picked out of its stdout, and its exit reported. Everything after the reply is the router's to
 * forward; until then it is read and dropped, so a full pipe never blocks the worker. Its blocking pipe calls run on
 * [Dispatchers.IO].
 */
internal class Worker private constructor(
    val serial: Long,
    private val child: PipedChild,
) {
    val started: TimeMark = TimeSource.Monotonic.markNow()

    private var open = true

    /** Writes one line. A worker that died cannot take it, and its exit is reported anyway, so a failure is let go. */
    suspend fun send(line: String) {
        if (!open) return
        withContext(Dispatchers.IO) {
            try {
                child.stdin.write((line + "\n").encodeToByteArray())
            } catch (_: ProcessException) {
                // Its exit says what happened.
            }
        }
    }

    /** Asks the worker to end [session], then closes its stdin: a worker that misses the line still ends on EOF. */
    suspend fun end(session: SessionId) {
        send(endLine(session))
        open = false
        withContext(Dispatchers.IO) { child.stdin.close() }
    }

    /** Stops it and everything it started; on Unix that is SIGKILL, which a stuck worker cannot ignore. */
    fun kill() {
        child.kill()
    }

    companion object {
        /**
         * Starts [command], sends it [open], and calls [onExit] with whether it exited with status 0. The deferred
         * gives the `open` reply, or null if the worker ended without one. Throws [ProcessException] when the program
         * does not start.
         */
        suspend fun spawn(
            scope: CoroutineScope,
            command: Command,
            serial: Long,
            open: String,
            onExit: (Boolean) -> Unit,
        ): Pair<Worker, Deferred<Opened?>> {
            val child = withContext(Dispatchers.IO) { command.spawnPipes() }
            val reply = CompletableDeferred<Opened?>()
            val reader =
                scope.launch(Dispatchers.IO) {
                    child.stdout.forEachLine { line -> if (!reply.isCompleted) opened(line)?.let(reply::complete) }
                    reply.complete(null)
                }
            scope.launch(Dispatchers.IO) { child.stderr.forEachLine {} }
            scope.launch {
                val status = exitOf(child)
                withTimeoutOrNull(DRAIN) { reader.join() }
                withContext(Dispatchers.IO) { child.close() }
                onExit(status?.success == true)
            }
            return Worker(serial, child).also { it.send(open) } to reply
        }
    }
}

/**
 * Waits for the child to end; null when its status cannot be read, which counts as a failure. Polled between delays
 * rather than in a blocking wait, so sixteen workers do not hold sixteen threads.
 */
private suspend fun exitOf(child: PipedChild): ExitStatus? =
    try {
        var status = child.exitStatus()
        while (status == null) {
            delay(EXIT_POLL)
            status = child.exitStatus()
        }
        status
    } catch (_: ProcessException) {
        null
    }

/** Calls [line] with each line read, without its `\n`, until the end of the stream; a last unended line counts. */
private fun ChildOutput.forEachLine(line: (String) -> Unit) {
    val chunk = ByteArray(CHUNK)
    var pending = ByteArray(0)
    var read = read(chunk)
    while (read >= 0) {
        var start = 0
        for (at in 0 until read) {
            if (chunk[at] == NEWLINE) {
                line((pending + chunk.copyOfRange(start, at)).decodeToString())
                pending = ByteArray(0)
                start = at + 1
            }
        }
        pending += chunk.copyOfRange(start, read)
        read = read(chunk)
    }
    if (pending.isNotEmpty()) line(pending.decodeToString())
}
