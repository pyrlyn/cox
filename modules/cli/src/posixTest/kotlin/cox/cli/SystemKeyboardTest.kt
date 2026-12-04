package cox.cli

import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import platform.posix.SIGINT
import platform.posix.raise
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

/** A real SIGINT: had the handler not been installed, it would end the test process. */
class SystemKeyboardTest {
    @Test
    fun eachCtrlCIsCountedInsteadOfEndingTheProcess() =
        runBlocking {
            coroutineScope {
                val presses = SystemKeyboard.interrupts(this)
                raise(SIGINT)
                raise(SIGINT)
                val counted = withTimeout(1.seconds) { listOf(presses.receive(), presses.receive()) }
                assertEquals(listOf(Unit, Unit), counted)
                coroutineContext.cancelChildren()
            }
        }
}
