package cox.sandbox.testkit

import cox.protocol.ToolError
import cox.protocol.ToolException
import cox.sandbox.ChildCommand
import cox.sandbox.CommandRun
import cox.sandbox.CommandRunner
import cox.sandbox.Stop
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration

/** The code a scripted run that timed out reports: a shell ended by `SIGTERM`, 128 + 15, as the real runner sees. */
public const val TERMINATED_CODE: Int = 143

/** One piece of scripted terminal output, produced [after] the previous one (or the start). */
public class FakeChunk(
    /** The raw bytes, as a terminal would deliver them. */
    public val bytes: ByteArray,
    /** How long the command takes before producing it; virtual time under `runTest`. */
    public val after: Duration = Duration.ZERO,
) {
    /** [text] as UTF-8. */
    public constructor(text: String, after: Duration = Duration.ZERO) : this(text.encodeToByteArray(), after)
}

/** How a scripted command ends after its last chunk. */
public sealed interface FakeEnd {
    /** It exits with [code] [after] its last chunk. */
    public data class Exit(
        /** The exit code, or 128 plus a signal, as [CommandRun.code] reports it. */
        public val code: Int,
        /** How long it runs after its last chunk. */
        public val after: Duration = Duration.ZERO,
    ) : FakeEnd

    /** It never ends by itself: only the timeout or a cancellation ends the run. */
    public data object Hang : FakeEnd

    /** It cannot be started: the run fails with this error before any output, as a missing program does. */
    public data class Fail(
        /** The failure the runner reports. */
        public val error: ToolError = ToolError.Io,
    ) : FakeEnd
}

/** What one scripted command does: its output, then its end. */
public class FakeRun(
    /** The output, in order. */
    public val chunks: List<FakeChunk> = emptyList(),
    /** How it ends. */
    public val end: FakeEnd = FakeEnd.Exit(0),
)

/**
 * A [CommandRunner] that starts nothing: [script] says what each command prints and how it ends, and the run follows
 * the real runner's contract on top of it, so a tool's handling of output, exit codes, timeouts and cancellation is
 * tested without a process. Time is `delay`, so under `runTest` a timeout of minutes passes at once.
 */
public class FakeCommandRunner(
    private val script: (ChildCommand) -> FakeRun,
) : CommandRunner {
    private val started = mutableListOf<ChildCommand>()

    /** Every command the runner was asked to run, in order, including ones that failed to start. */
    public val commands: List<ChildCommand> get() = started.toList()

    /** How many runs ended because their caller was cancelled. */
    public var cancelled: Int = 0
        private set

    override suspend fun run(
        command: ChildCommand,
        timeout: Duration,
        output: suspend (ByteArray) -> Unit,
    ): CommandRun {
        started += command
        val run = script(command)
        val end = run.end
        if (end is FakeEnd.Fail) throw ToolException(end.error)
        val raw = mutableListOf<ByteArray>()
        var clock = Duration.ZERO
        try {
            val code =
                withTimeoutOrNull(timeout) {
                    for (chunk in run.chunks) {
                        delay(chunk.after)
                        clock += chunk.after
                        raw += chunk.bytes
                        output(chunk.bytes)
                    }
                    when (end) {
                        is FakeEnd.Exit -> {
                            delay(end.after)
                            clock += end.after
                            end.code
                        }

                        FakeEnd.Hang -> {
                            awaitCancellation()
                        }

                        is FakeEnd.Fail -> {
                            error("a failing script never starts")
                        }
                    }
                }
            val bytes = concat(raw)
            return if (code == null) {
                CommandRun(bytes, TERMINATED_CODE, Stop.TIMED_OUT, timeout)
            } else {
                CommandRun(bytes, code, null, clock)
            }
        } catch (cancel: CancellationException) {
            cancelled++
            throw cancel
        }
    }

    private fun concat(parts: List<ByteArray>): ByteArray {
        val out = ByteArray(parts.sumOf { it.size })
        var at = 0
        for (part in parts) {
            part.copyInto(out, at)
            at += part.size
        }
        return out
    }
}
