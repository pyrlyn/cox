package cox.cli

import cli.Matches
import cox.config.LoadedConfig
import cox.protocol.Config
import cox.sanitize.DisplayWidth
import cox.sanitize.sanitize
import cox.sanitize.scrub
import cox.session.Opened
import cox.session.Origin
import cox.session.SessionSpec
import cox.tui.State
import cox.tui.TuiSettings
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.produce
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.io.files.Path
import kotlin.time.Duration.Companion.milliseconds

// The plain surface never fits text to a width, so any measure serves the state it keeps for the status row.
private val UNMEASURED = DisplayWidth { it.length }

/**
 * A bare `cox`: the terminal UI on a session built like `cox run`'s, or the plain surface where `--plain`,
 * `tui.screen_reader` or `COX_PLAIN=1` asks for it.
 */
internal suspend fun bare(
    matches: Matches,
    loaded: LoadedConfig,
    place: RunPlace,
): Int {
    val wanted = TuiSettings.of(loaded.tree["tui"]).screenReader || place.host.environment["COX_PLAIN"] == "1"
    return if (wanted) plain(matches, loaded, place) else interactive(matches, loaded, place)
}

/**
 * `cox --plain`: the plain surface on a session built like `cox run`'s, with the line's first prompt and `--resume` or
 * `--continue`. It reads lines, so it needs no terminal of its own and runs on every target, in a pipe too.
 */
private suspend fun plain(
    matches: Matches,
    loaded: LoadedConfig,
    place: RunPlace,
): Int =
    guarded(place.host.console) { detached ->
        val start = TuiStart(matches.value("prompt"), resumed(matches, place.home, Path(place.places().cwd)))
        val resume = start.resume?.let(Origin::Resume)
        val opened = place.open(loaded.config, null, resume, detached, asks = true, surface = SessionSpec.TUI)
        try {
            plainSession(opened, start, TuiSettings.of(loaded.tree["tui"]), place.host)
        } finally {
            opened.close()
        }
        EXIT_OK
    }

@OptIn(ExperimentalCoroutinesApi::class)
private suspend fun plainSession(
    opened: Opened,
    start: TuiStart,
    settings: TuiSettings,
    host: Host,
) = coroutineScope {
    val screen = PlainScreen(host.console)
    // A server that did not start or could not be sandboxed: the session goes on without it.
    opened.warnings.forEach { screen.line("warning", sanitize(scrub(it))) }
    start.resume?.let { screen.line("notice", "resumed session ${it.value}") }
    val surface = PlainSurface(opened.session, screen, statusState(opened.config), settings.showThinking == "full")
    // Assistive technology may still be announcing the terminal when cox starts.
    host.environment["COX_AX_STARTUP_QUIET_MS"]?.toLongOrNull()?.let { delay(it.milliseconds) }
    val lines = produce { while (true) send(host.stdin() ?: break) }
    surface.drive(
        start.prompt,
        PlainInput(
            lines,
            host.devices.terminal.keyboard
                .interrupts(this),
            echo = !host.devices.terminal.keyboard.echoes,
        ),
    )
    coroutineContext.cancelChildren()
}

/** The status row's state for [config]'s session: its modes, and the budget its cost is shown against. */
internal fun statusState(
    config: Config,
    columns: DisplayWidth = UNMEASURED,
): State =
    State(config.permissions.mode, config.sandbox.mode, columns).apply {
        status.budgetCapUsd = config.budget.sessionUsd
        status.budgetWarnAt = config.budget.warnAt
    }
