package cox.cli

import cox.config.LoadedConfig
import cox.core.Router
import cox.protocol.CommandRow
import cox.protocol.Level
import cox.render.SyntaxHighlighter
import cox.render.readThemeCatalog
import cox.sandbox.Sandbox
import cox.sanitize.sanitize
import cox.sanitize.scrub
import cox.session.Opened
import cox.session.hostMachine
import cox.syntax.TreeSitterHighlights
import cox.tui.Caps
import cox.tui.CapsProbe
import cox.tui.Cell
import cox.tui.State
import cox.tui.TERMINAL_COLUMNS
import cox.tui.TuiSettings
import kotlinx.io.files.Path
import tessera.terminal.Terminal

/** The terminal UI's own inputs, read once: `[tui]`, the keymap and what the terminal can do. */
internal class TuiSetup(
    val settings: TuiSettings,
    val place: RunPlace,
    val loaded: LoadedConfig,
    val terminal: Terminal,
) {
    private val env = place.host.environment
    private val keys = loadKeymap(place.home, userHome(env))

    // A broken theme file is a notice and is left out; the built-ins are always there.
    private val themes = readThemeCatalog(Path(place.home, "themes"))

    // The probe owns the terminal while it asks, so it runs once, before any loop starts; `auto` asks for the
    // background in the same round trip.
    private val queried = CapsProbe.query(terminal, background = settings.asksBackground(env::get))
    val caps: Caps = queried.applyTo(Caps.detect(env::get)).apply(settings.caps)

    /** `[tui.status_line]`; read here because its command runs in the runtime, not in the state. */
    val statusLine: StatusLineSettings = StatusLineSettings.of(loaded.tree["tui"])

    /** A fresh state for [opened], dressed by the settings, with what the user should know as notices. */
    fun state(opened: Opened): State {
        val config = opened.config
        val state = statusState(config, TERMINAL_COLUMNS)
        val said = settings.apply(state, env::get, backgroundDark = queried.dark, catalog = themes.themes)
        state.keymap = keys.first.keymap
        state.caps = caps
        state.cwd = place.places().cwd
        state.thinkPrice = Router.THINK_PRICE
        state.highlighter = SyntaxHighlighter(TreeSitterHighlights)
        // A command's file is repository text, so what the palette and `/help` print of it is cleaned first.
        state.fileCommands =
            opened.extensions.commandRows().map { CommandRow(it.name, sanitize(it.usage), sanitize(scrub(it.help))) }
        (opened.warnings + themes.warnings + said + keys.second).forEach {
            state.transcript += Cell.Notice(Level.WARN, sanitize(scrub(it)))
        }
        return state
    }

    /** Where [opened]'s status command runs: the session's sandbox policy over its workspace roots. */
    fun statusLineHost(opened: Opened): StatusLineHost {
        val places = place.places()
        val project = places.projectRoot ?: places.cwd
        val machine = hostMachine()
        val config = opened.config
        return StatusLineHost(
            sandbox = machine.shell?.let { Sandbox(machine.host, it.paths) },
            policy = config.sandbox.policy(),
            roots = config.core.workspaceRoots.ifEmpty { listOf(project) },
            environment = env,
            session = opened.session.id,
            project = project,
        )
    }
}
