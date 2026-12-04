package cox.cli

import cox.cli.interrupts.cox_catch_interrupts
import cox.cli.interrupts.cox_release_interrupts
import cox.cli.interrupts.cox_take_interrupts
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import platform.posix.STDIN_FILENO
import platform.posix.isatty

/** How often the count of Ctrl+C presses is read: far below what a person notices, far above a busy loop. */
private const val POLL_MILLIS = 50L

/** This process's own terminal: Ctrl+C is SIGINT, counted while the surface runs, and a terminal echoes typed lines. */
@OptIn(ExperimentalForeignApi::class)
internal object SystemKeyboard : Keyboard {
    override val echoes: Boolean get() = isatty(STDIN_FILENO) != 0

    override fun interrupts(scope: CoroutineScope): ReceiveChannel<Unit> {
        val presses = Channel<Unit>(Channel.UNLIMITED)
        // Caught before the first poll, so a press the moment the prompt shows is counted rather than fatal.
        cox_catch_interrupts()
        val polling =
            scope.launch {
                while (true) {
                    repeat(cox_take_interrupts()) { presses.send(Unit) }
                    delay(POLL_MILLIS)
                }
            }
        // On completion rather than in a `finally`: SIGINT gets its default back even when the scope ends before the
        // loop first runs.
        polling.invokeOnCompletion {
            cox_release_interrupts()
            presses.close()
        }
        return presses
    }
}
