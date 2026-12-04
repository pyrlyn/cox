package cox.tui

import tessera.core.Buffer
import tessera.core.Position
import tessera.terminal.Hyperlinks
import tessera.terminal.MouseAction

/**
 * The UI the loop runs: input and the session's events go through [update], the terminal's own effects go back to
 * the loop, and everything else a [Cmd] asks for (a submission, a fetch, a new session) goes to [commands], so the
 * session's I/O stays outside the state. [Cmd.Clear], [Cmd.Fork] and [Cmd.Handoff] go to [commands] and end the loop:
 * the runtime opens the next session.
 */
public class CoxApp(
    private val state: State,
    private val commands: (Cmd) -> Unit,
) : LoopApp<Msg> {
    override fun update(input: LoopInput<Msg>): List<TerminalEffect> {
        val msg = message(input) ?: return emptyList()
        return update(state, msg).mapNotNull { cmd ->
            effect(cmd).also { if (it == null || leaves(cmd)) commands(cmd) }
        }
    }

    private var links: Hyperlinks? = null

    override fun takeFinished(width: Int): List<Linked> {
        val look = state.look(width)
        val paint = Paint(state.depth)
        return state.takeFinished().map { cell ->
            View.cell(cell, look, paint).let { Linked(it, paint.links.resolve(it, state.cwd, state.caps.osc8)) }
        }
    }

    override fun view(frame: Buffer): Position {
        val paint = Paint(state.depth)
        return View.draw(state, frame, paint).also { links = paint.links.resolve(frame, state.cwd, state.caps.osc8) }
    }

    override fun links(): Hyperlinks? = links

    /** The mouse only scrolls: the archive's clicks on a card come with the overlay slice. */
    private fun message(input: LoopInput<Msg>): Msg? =
        when (input) {
            is LoopInput.Press -> {
                Msg.Press(input.key)
            }

            is LoopInput.Paste -> {
                Msg.Paste(input.text)
            }

            is LoopInput.Focus -> {
                Msg.Focus(input.focused)
            }

            is LoopInput.Resize -> {
                Msg.Resize(input.width, input.height)
            }

            LoopInput.Tick -> {
                Msg.Tick
            }

            is LoopInput.Message -> {
                input.message
            }

            is LoopInput.Mouse -> {
                when (input.event.action) {
                    MouseAction.ScrollUp -> Msg.Wheel(up = true)
                    MouseAction.ScrollDown -> Msg.Wheel(up = false)
                    else -> null
                }
            }
        }

    private fun effect(cmd: Cmd): TerminalEffect? =
        when (cmd) {
            is Cmd.Copy -> TerminalEffect.Copy(cmd.text)

            is Cmd.ShowProgress -> TerminalEffect.ShowProgress(cmd.progress)

            is Cmd.Notify -> TerminalEffect.Notify(cmd.title, cmd.body)

            Cmd.Quit -> TerminalEffect.Quit

            // These leave the loop too: the runtime opens the next session and a fresh state.
            Cmd.Clear, is Cmd.Fork, is Cmd.Handoff -> TerminalEffect.Quit

            else -> null
        }

    private fun leaves(cmd: Cmd): Boolean = cmd == Cmd.Clear || cmd is Cmd.Fork || cmd is Cmd.Handoff
}
