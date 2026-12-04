package cox.cli

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel

/** The terminal behind a line-reading surface: its Ctrl+C presses, and whether it shows what is typed. */
internal interface Keyboard {
    /** Whether typed text shows without cox printing it: a terminal echoes it, a pipe does not. */
    val echoes: Boolean

    /** Each Ctrl+C, while [scope] runs. */
    fun interrupts(scope: CoroutineScope): ReceiveChannel<Unit>

    companion object {
        /** A pipe: nothing is echoed and no key is pressed. */
        val PIPE: Keyboard =
            object : Keyboard {
                override val echoes: Boolean = false

                override fun interrupts(scope: CoroutineScope): ReceiveChannel<Unit> = Channel()
            }
    }
}
