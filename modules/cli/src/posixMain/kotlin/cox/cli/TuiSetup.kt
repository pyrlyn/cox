package cox.cli

import cox.config.LoadedConfig
import cox.core.Router
import cox.protocol.Level
import cox.render.SyntaxHighlighter
import cox.render.readThemeCatalog
import cox.sanitize.sanitize
import cox.sanitize.scrub
import cox.session.Opened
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

    // The probe owns the terminal while it asks, so it runs once, before any loop starts.
    val caps: Caps = CapsProbe.query(terminal).applyTo(Caps.detect(env::get)).apply(settings.caps)

    /** A fresh state for [opened], dressed by the settings, with what the user should know as notices. */
    fun state(opened: Opened): State {
        val config = opened.config
        val state = State(config.permissions.mode, config.sandbox.mode, TERMINAL_COLUMNS)
        val said = settings.apply(state, env::get, backgroundDark = null, catalog = themes.themes)
        state.keymap = keys.first.keymap
        state.caps = caps
        state.cwd = place.places().cwd
        state.thinkPrice = Router.THINK_PRICE
        state.highlighter = SyntaxHighlighter(TreeSitterHighlights)
        (opened.warnings + themes.warnings + said + keys.second).forEach {
            state.transcript += Cell.Notice(Level.WARN, sanitize(scrub(it)))
        }
        return state
    }
}
