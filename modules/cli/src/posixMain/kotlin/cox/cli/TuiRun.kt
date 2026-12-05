package cox.cli

import cox.config.LoadedConfig
import cox.core.Router
import cox.core.turnMarks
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
import cox.session.Origin
import cox.session.SessionException
import cox.session.SessionSpec
import cox.syntax.TreeSitterHighlights
import cox.tui.Ask
import cox.tui.Caps
import cox.tui.CapsProbe
import cox.tui.Cell
import cox.tui.Cmd
import cox.tui.CoxApp
import cox.tui.LoopSettings
import cox.tui.Msg
import cox.tui.Replay
import cox.tui.ResumedTurn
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
 * one; `/fork` and `/handoff` close it and open its child. The loop blocks its thread, so it runs on the IO dispatcher
 * and the session's work on the default one.
 */
internal suspend fun runTui(
    start: TuiStart,
    loaded: LoadedConfig,
    place: RunPlace,
    terminal: Terminal,
): Int =
    guarded(place.host.console) { detached ->
        val setup = TuiSetup(TuiSettings.of(loaded.tree["tui"]), place, loaded, terminal)
        var next: TuiStart? = start
        while (next != null) {
            val (opened, said) = place.openNext(loaded, next, detached)
            next =
                try {
                    session(setup, opened, next.prompt, said)
                } finally {
                    opened.close()
                }
        }
        EXIT_OK
    }

/**
 * The session [start] asks for, with what the user should be told about it. A child that cannot be opened leaves the
 * user in its parent, as the archive did: the parent was closed first, so it is resumed, with a warning.
 */
private suspend fun RunPlace.openNext(
    loaded: LoadedConfig,
    start: TuiStart,
    detached: CoroutineScope,
): Pair<Opened, Cell.Notice?> {
    val origin =
        start.origin
            ?: return open(
                loaded.config,
                null,
                start.resume?.let(Origin::Resume),
                detached,
                surface = SessionSpec.TUI,
            ) to
                null
    val what = origin.what()
    var failed = ""
    val child =
        try {
            open(loaded.config, null, origin, detached, surface = SessionSpec.TUI)
        } catch (e: SessionException) {
            null.also { failed = e.error.message }
        } catch (e: StoreException) {
            null.also { failed = e.message.orEmpty() }
        } catch (e: ProviderException) {
            null.also { failed = e.message.orEmpty() }
        }
    return child?.let { it to Cell.Notice(Level.INFO, "$what: session ${it.session.id}, child of ${origin.parent}") }
        ?: (
            open(loaded.config, null, Origin.Resume(origin.parent), detached, surface = SessionSpec.TUI) to
                Cell.Notice(Level.WARN, sanitize(scrub("$what failed: $failed; still in ${origin.parent}")))
        )
}

// The archive's announcement. There is no summariser before compaction lands, so a handoff carries none and says so.
private fun Origin.Child.what(): String =
    when (this) {
        is Origin.Fork -> turn?.let { "fork at T$it" } ?: "fork at the latest turn"
        is Origin.Handoff -> if (summary == null) "handoff (no summary: the summariser returned nothing)" else "handoff"
    }

/** The session a command that leaves the loop asks for next, or `null` for any other command. */
private fun leaving(
    cmd: Cmd,
    parent: SessionId,
): TuiStart? =
    when (cmd) {
        Cmd.Clear -> TuiStart(null, null)
        is Cmd.Fork -> TuiStart(null, null, Origin.Fork(parent, cmd.turn))
        is Cmd.Handoff -> TuiStart(null, null, Origin.Handoff(parent, cmd.objective))
        else -> null
    }

/**
 * One session in the loop, its history replayed first (empty for a new one) and [said] after the setup's notices;
 * what it asked to open next, or `null` when the user quit.
 */
private suspend fun session(
    setup: TuiSetup,
    opened: Opened,
    prompt: String?,
    said: Cell.Notice?,
): TuiStart? {
    val session = opened.session
    val state = setup.state(opened)
    Replay.seed(state, session.history(), session.turnMarks().map { ResumedTurn(it.seq, it.index, it.files) })
    said?.let { state.transcript += it }
    state.files = atFiles(state.cwd)
    state.gitBranches = gitBranches(state.cwd)
    state.sessions = projectSessions(setup.place.home, state.cwd, Clock.System.now().epochSeconds)
    val inbox = Channel<Msg>(Channel.UNLIMITED)
    var next: TuiStart? = null
    coroutineScope {
        val work = CoroutineScope(coroutineContext + Dispatchers.Default + Job(coroutineContext[Job]))
        work.launch { for (event in session.events) inbox.send(Msg.Session(event)) }
        if (setup.settings.git) work.launch { pollGit(state.cwd, inbox) }
        // The records are files, read on the IO dispatcher so a slow disk never holds up the session's work.
        work.launch(Dispatchers.IO) { pollSiblings(opened, inbox) }
        val script =
            if (setup.statusLine.command.isEmpty()) {
                null
            } else {
                state.startStatusLine(setup.statusLine, setup.statusLineHost(opened), work, inbox)
            }
        prompt?.let { work.launch { session.submit(Submission.UserTurn(it, emptyList(), false)) } }
        val fetcher = TuiFetch(state.cwd, setup.place.home, opened::rolloutOf)
        val plugins = TuiPlugins(opened, setup.loaded.config, setup.place, work, inbox).also { it.start() }
        val app =
            CoxApp(state) { cmd ->
                val ask = (cmd as? Cmd.Fetch)?.ask
                val leaves = leaving(cmd, session.id)
                when {
                    ask is Ask.StatusLine -> {
                        script?.trySend(ask)
                    }

                    leaves != null -> {
                        next = leaves
                    }

                    plugins.perform(cmd) -> {}

                    else -> {
                        perform(cmd, work, inbox, fetcher) { session.submit(it) }
                    }
                }
            }
        try {
            withContext(Dispatchers.IO) {
                TuiLoop(setup.terminal, LoopSettings(setup.caps, setup.settings.mouse), inbox).run(app)
            }
        } finally {
            plugins.close()
        }
        work.cancel()
    }
    return next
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
