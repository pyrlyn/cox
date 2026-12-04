package cox.cli

import cox.config.LoadedConfig
import cox.core.Router
import cox.protocol.Event
import cox.protocol.Level
import cox.protocol.ProviderException
import cox.protocol.SessionId
import cox.protocol.StoreException
import cox.protocol.Submission
import cox.render.SyntaxHighlighter
import cox.sanitize.sanitize
import cox.sanitize.scrub
import cox.session.Opened
import cox.session.SessionException
import cox.syntax.TreeSitterHighlights
import cox.tui.Caps
import cox.tui.CapsProbe
import cox.tui.Cell
import cox.tui.Cmd
import cox.tui.CoxApp
import cox.tui.LoopSettings
import cox.tui.Msg
import cox.tui.Replay
import cox.tui.State
import cox.tui.TERMINAL_COLUMNS
import cox.tui.TuiLoop
import cox.tui.TuiSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tessera.terminal.Terminal
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds

/** How often the status line's git segment and the sibling sessions are refreshed, as the archive polled them. */
private const val POLL_SECONDS = 2

/**
 * Runs the terminal UI on [terminal] until the user quits: a session opened like `cox run`'s, its events folded
 * into the state, and the commands the state returns performed here. `/clear` closes the session and opens a new
 * one. The loop blocks its thread, so it runs on the IO dispatcher and the session's work on the default one.
 */
internal suspend fun runTui(
    start: TuiStart,
    loaded: LoadedConfig,
    place: RunPlace,
    terminal: Terminal,
): Int {
    val console = place.host.console
    val context = currentCoroutineContext()
    // Where a detached `bash` keeps running; it ends with the UI.
    val detached = CoroutineScope(context + SupervisorJob(context[Job]))
    return try {
        val setup = TuiSetup(TuiSettings.of(loaded.tree["tui"]), place, loaded, terminal)
        var next: TuiStart? = start
        while (next != null) {
            val opened = place.open(loaded.config, null, next.resume, detached)
            val cleared =
                try {
                    session(setup, opened, next)
                } finally {
                    opened.close()
                }
            next = if (cleared) TuiStart(null, null) else null
        }
        EXIT_OK
    } catch (e: Refused) {
        fail(e.message.orEmpty(), console)
    } catch (e: SessionException) {
        fail(e.error.message, console)
    } catch (e: ProviderException) {
        fail(e.message.orEmpty(), console)
    } catch (e: StoreException) {
        fail(e.message.orEmpty(), console)
    } finally {
        detached.cancel()
    }
}

/** One session in the loop; `true` when it ended with `/clear`. */
private suspend fun session(
    setup: TuiSetup,
    opened: Opened,
    start: TuiStart,
): Boolean {
    val session = opened.session
    val state = setup.state(opened)
    if (start.resume != null) Replay.seed(state, session.history())
    state.files = atFiles(state.cwd)
    state.gitBranches = gitBranches(state.cwd)
    state.sessions = projectSessions(setup.place.home, state.cwd, Clock.System.now().epochSeconds)
    val inbox = Channel<Msg>(Channel.UNLIMITED)
    var cleared = false
    coroutineScope {
        val work = CoroutineScope(coroutineContext + Dispatchers.Default + Job(coroutineContext[Job]))
        work.launch { for (event in session.events) inbox.send(Msg.Session(event)) }
        if (setup.settings.git) work.launch { pollGit(state.cwd, inbox) }
        // The records are files, read on the IO dispatcher so a slow disk never holds up the session's work.
        work.launch(Dispatchers.IO) { pollSiblings(opened, inbox) }
        start.prompt?.let { work.launch { session.submit(Submission.UserTurn(it, emptyList(), false)) } }
        val fetcher = TuiFetch(state.cwd, setup.place.home, opened::rolloutOf)
        val app =
            CoxApp(state) { cmd ->
                if (cmd == Cmd.Clear) cleared = true
                perform(cmd, work, inbox, fetcher) { session.submit(it) }
            }
        withContext(Dispatchers.IO) {
            TuiLoop(setup.terminal, LoopSettings(setup.caps, setup.settings.mouse), inbox).run(app)
        }
        work.cancel()
    }
    return cleared
}

/** A command the state asked for, off the loop's thread so the UI never waits on the session or on git. */
private fun perform(
    cmd: Cmd,
    work: CoroutineScope,
    inbox: SendChannel<Msg>,
    fetcher: TuiFetch,
    submit: suspend (Submission) -> Unit,
) {
    when (cmd) {
        is Cmd.Submit -> {
            work.launch { submit(cmd.submission) }
        }

        is Cmd.Fetch -> {
            fetcher.fetch(cmd.ask, work, inbox)
        }

        is Cmd.PersistConfig -> {
            fetcher.persist(cmd, work, inbox)
        }

        is Cmd.Fork, is Cmd.Handoff -> {
            val said = "a child session is not built into the terminal UI yet; use `cox run --resume`"
            inbox.trySend(Msg.Session(Event.Notice(Level.INFO, said)))
        }

        else -> {}
    }
}

private suspend fun pollGit(
    cwd: String,
    inbox: SendChannel<Msg>,
) {
    while (true) {
        inbox.send(Msg.Git(gitStatus(cwd)))
        delay(POLL_SECONDS.seconds)
    }
}

/** The other sessions of this project for `/agents` and the status line's count. */
private suspend fun pollSiblings(
    opened: Opened,
    inbox: SendChannel<Msg>,
) {
    while (true) {
        inbox.send(Msg.Agents(opened.siblings()))
        delay(POLL_SECONDS.seconds)
    }
}
