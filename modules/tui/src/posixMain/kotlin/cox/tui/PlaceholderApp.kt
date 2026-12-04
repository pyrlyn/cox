package cox.tui

import tessera.core.Buffer
import tessera.core.Position
import tessera.core.Style

/**
 * The view the loop runs until the UI state lands (K6c): one line of text and the quit keys. It proves the loop, the
 * region and the restore on a real terminal.
 */
public class PlaceholderApp<M>(
    private val keymap: Keymap = Keymap.default(),
) : LoopApp<M> {
    override fun update(input: LoopInput<M>): List<TerminalEffect> {
        val quit = input is LoopInput.Press && keymap.resolve(input.key, KeyContext.Idle) == KeyAction.Quit
        return if (quit) listOf(TerminalEffect.Quit) else emptyList()
    }

    override fun view(frame: Buffer): Position? {
        TEXT.take(frame.width).forEachIndexed { x, c -> frame.setCell(x, 0, c.toString(), Style.Default) }
        return null
    }

    private companion object {
        const val TEXT = "cox · the terminal UI is being rebuilt · Ctrl+C quits"
    }
}
