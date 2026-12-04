package cox.cli

import cox.protocol.Level
import cox.protocol.SandboxPolicy
import cox.protocol.SessionId
import cox.sandbox.Sandbox
import cox.tui.Ask
import cox.tui.Cell
import cox.tui.Msg
import cox.tui.State
import cox.tui.StatusScript
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

private const val DEBOUNCE_MS = 300

/** Quiet time after the last input before the command runs, Claude Code's statusline debounce. */
internal val STATUS_LINE_DEBOUNCE: Duration = DEBOUNCE_MS.milliseconds

/**
 * The status command's runner, until [asks] closes: each ask runs [run] [STATUS_LINE_DEBOUNCE] after the last one
 * arrived, a newer ask cancels the run in flight (which kills its command), and with [refresh] set the last ask runs
 * again on that period while nothing else is pending. Every finished run's line goes to [out].
 *
 * Its state is shared between the coroutines it launches, so it must run on a dispatcher that runs one at a time.
 */
internal suspend fun <T> statusLineLoop(
    asks: ReceiveChannel<T>,
    refresh: Duration?,
    run: suspend (T) -> String?,
    out: suspend (String?) -> Unit,
) {
    coroutineScope {
        var last: T? = null
        var pending: Job? = null
        // One job both waits out the debounce and runs, so cancelling it stops either.
        val start = { ask: T, wait: Duration ->
            launch {
                delay(wait)
                val line = run(ask)
                // A run cancelled after its command answered is still stale.
                ensureActive()
                out(line)
            }
        }
        val refresher =
            refresh?.let { period ->
                launch {
                    while (true) {
                        delay(period)
                        val ask = last
                        if (pending?.isActive != true && ask != null) pending = start(ask, Duration.ZERO)
                    }
                }
            }
        for (ask in asks) {
            last = ask
            pending?.cancel()
            pending = start(ask, STATUS_LINE_DEBOUNCE)
        }
        refresher?.cancel()
    }
}

/** Where the status command of one session runs: the sandbox, the session's policy and roots, and its identity. */
internal class StatusLineHost(
    val sandbox: Sandbox?,
    val policy: SandboxPolicy,
    val roots: List<String>,
    val environment: Map<String, String>,
    val session: SessionId,
    val project: String,
)

/**
 * Starts the runner in [scope] and turns the script row on, answering each ask into [answers]; `null` when no command
 * is set, or when [host] cannot wrap it, which leaves one warning and no row: the command never runs bare.
 */
internal fun State.startStatusLine(
    settings: StatusLineSettings,
    host: StatusLineHost,
    scope: CoroutineScope,
    answers: SendChannel<Msg>,
): SendChannel<Ask.StatusLine>? {
    val shell =
        settings.command.takeIf { it.isNotEmpty() }?.let { statusLineShell(host.sandbox, host.policy, host.roots, it) }
    if (shell !is StatusLineShell.Runs) {
        if (shell is StatusLineShell.Off) transcript += Cell.Notice(Level.WARN, "tui.status_line is off: ${shell.why}")
        return null
    }
    val argv = shell.argv
    statusScript = StatusScript(enabled = true)
    val cwd = cwd
    val run = StatusLineRun(argv, host.roots.firstOrNull() ?: cwd, host.environment, settings.timeoutMs.milliseconds)
    // Only the newest input matters: the runner debounces anyway.
    val asks = Channel<Ask.StatusLine>(Channel.CONFLATED)
    scope.launch(Dispatchers.Default.limitedParallelism(1)) {
        statusLineLoop(
            asks,
            settings.refresh,
            { ask -> runStatusLine(run, statusLineInput(ask.input, host.session, cwd, host.project), ask.columns) },
        ) { answers.send(Msg.StatusLine(it)) }
    }
    return asks
}
