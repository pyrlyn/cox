package cox.session

import kotlin.time.Duration

/**
 * One short command on pipes: what runs, where, with exactly which environment, what it reads on stdin, how long it
 * may take and how much of its stdout and stderr is kept.
 */
public class PipedCommand(
    public val argv: List<String>,
    public val cwd: String,
    /** The child's whole environment; nothing of this process's own is passed on. */
    public val env: Map<String, String>,
    public val stdin: ByteArray,
    public val timeout: Duration,
    public val caps: PipedCaps,
)

/** How many bytes of a [PipedCommand]'s stdout and stderr are kept; the rest is read and dropped. */
public class PipedCaps(
    public val stdout: Int,
    public val stderr: Int,
)

/** How a [PipedCommand] ended: its exit code (`null` when a signal ended it), and the kept stdout and stderr. */
public class PipedRun(
    public val code: Int?,
    public val stdout: ByteArray,
    public val stderr: ByteArray,
    /** It ran past its timeout and was killed with everything it started. */
    public val timedOut: Boolean,
)

/**
 * Runs a [PipedCommand] once: the status line command and the user's hook commands. A timeout, or the caller being
 * cancelled, kills the command and everything it started. `null` when it could not be started.
 */
public fun interface PipedRunner {
    public suspend fun run(command: PipedCommand): PipedRun?
}
