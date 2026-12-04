package cox.sandbox

import kotlin.time.Duration

private const val NUL = '\u0000'

/**
 * One process to start: what [Sandbox.command] produced plus where and with what environment it runs. Build it with
 * [SandboxedCommand.child] so a [LandlockPlan] is never dropped on the way to the runner. An empty [argv], a NUL in any
 * string, or an environment name that is empty or holds `=` is refused with [IllegalArgumentException].
 */
public data class ChildCommand(
    /**
     * The program and its arguments. A first element without `/` is looked up on the `PATH` of [env] (or
     * `/usr/bin:/bin` when [env] has none), relative entries against [cwd], exactly as an `execvp` in the child would;
     * [Sandbox.command] only ever puts `bwrap` there, every other program is already absolute.
     */
    public val argv: List<String>,
    /** The working directory the child changes into before it runs; it must exist. */
    public val cwd: String,
    /**
     * The child's whole environment. Nothing of the parent's environment is passed on: a variable missing here is
     * unset in the child, so the caller decides the allowlist.
     */
    public val env: Map<String, String>,
    /** The Landlock rules and network filter the child applies to itself before it runs; null for none. */
    public val landlock: LandlockPlan? = null,
) {
    init {
        require(argv.isNotEmpty()) { "sandbox: empty program argv" }
        // The kernel reads each of these as a NUL-terminated string, so an embedded NUL would silently cut it short.
        val texts = argv + cwd + env.keys + env.values + landlock?.writable.orEmpty()
        require(texts.none { NUL in it }) { "sandbox: NUL in a command" }
        require(env.keys.none { it.isEmpty() || '=' in it }) { "sandbox: malformed environment name" }
    }
}

/** This confined command, run in [cwd] with exactly [env] as its environment and its Landlock plan kept. */
public fun SandboxedCommand.child(
    cwd: String,
    env: Map<String, String>,
): ChildCommand = ChildCommand(argv, cwd, env, landlock)

/** Why a run was stopped before its command ended by itself. */
public enum class Stop {
    /** The timeout passed: the group got `SIGTERM`, then `SIGKILL` if it was still there after the grace. */
    TIMED_OUT,
}

/** How a finished run ended. */
public class CommandRun(
    /**
     * Every byte the terminal produced, in order: the same bytes the output callback saw, concatenated. They are raw
     * terminal output, so line ends arrive as `\r\n` and escape sequences are kept; cleaning them is the caller's.
     */
    public val raw: ByteArray,
    /**
     * The command's exit code, or 128 plus the number of the signal that ended it (137 for `SIGKILL`); null when the
     * command's own process was not seen to exit before the run ended, which only a stopped run can see.
     */
    public val code: Int?,
    /** Why the run was stopped early; null when the command ended by itself. */
    public val stopped: Stop?,
    /** Wall time from the start of the run until its result. */
    public val elapsed: Duration,
)

/**
 * Runs one command on a pseudo-terminal (40 rows, 120 columns) as the leader of a new session, so the command and
 * everything it starts form one process group that the runner can signal as a whole. Stdin, stdout and stderr are the
 * terminal; no other descriptor of this process reaches the child.
 *
 * The run ends in one of four ways:
 * - The command exits: once its own process is gone the terminal is drained for a short grace (half a second), so a
 *   background job it left behind that still holds the terminal cannot keep the run open; that job's group is then
 *   sent `SIGKILL`. [CommandRun.stopped] is null.
 * - [timeout] passes: the group gets `SIGTERM`, then `SIGKILL` two seconds later if anything of it is left, and
 *   [CommandRun.stopped] is [Stop.TIMED_OUT]. A stopped run always ends with `SIGKILL` to the group, so a child that
 *   ignores `SIGTERM` does not outlive it.
 * - The calling coroutine is cancelled: the group gets the same `SIGTERM`, grace and `SIGKILL`, the command's process
 *   is reaped, and the [kotlinx.coroutines.CancellationException] propagates; there is no result. Output produced
 *   after the cancellation is not delivered.
 * - [output] throws, or the runner fails mid-way: the group is sent `SIGKILL` at once, the terminal is closed, the
 *   process is reaped, and the exception propagates.
 *
 * Nothing outlives a run: not the reader of the terminal, not its descriptors, not the command's process (always
 * reaped, if need be shortly after the call returns). Only a process that left the group itself (`setsid`,
 * `setpgid`) escapes the group signal; the sandbox around the command is what confines that one.
 *
 * A command that cannot be started at all (a missing or non-executable program, a missing [ChildCommand.cwd], a
 * [LandlockPlan] the kernel refuses) fails with `ToolException(ToolError.Io)`; a confinement the child cannot apply is
 * never skipped.
 */
public fun interface CommandRunner {
    /**
     * Runs [command] until it ends, [timeout] passes or the caller is cancelled. [output] gets the terminal's bytes
     * chunk by chunk, in order, while the command runs; the next chunk waits until it returns.
     */
    public suspend fun run(
        command: ChildCommand,
        timeout: Duration,
        output: suspend (ByteArray) -> Unit,
    ): CommandRun
}
