package cox.mcp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import process.Command
import process.ProcessException
import process.runBounded
import kotlin.experimental.ExperimentalNativeApi
import kotlin.time.Duration.Companion.seconds

/**
 * Hands a URL to the platform opener; `false` when nothing could be started, and the URL already on screen is then
 * all the person has. [environment] reads one variable: without a display on Linux there is no browser to start.
 */
public class BrowserOpener(
    private val environment: (String) -> String?,
) : Opener {
    override suspend fun open(url: String): Boolean {
        val headless = os == LINUX && environment("DISPLAY") == null && environment("WAYLAND_DISPLAY") == null
        val argv = openerArgv(os, url)?.takeUnless { headless } ?: return false
        return withContext(Dispatchers.IO) {
            try {
                Command(argv.first(), argv.drop(1)).runBounded(OPENER_TIMEOUT, OPENER_OUTPUT).status.success
            } catch (_: ProcessException) {
                false
            }
        }
    }

    private companion object {
        val OPENER_TIMEOUT = 30.seconds
        const val OPENER_OUTPUT = 4L * 1024

        @OptIn(ExperimentalNativeApi::class)
        val os: String =
            when (Platform.osFamily) {
                OsFamily.WINDOWS -> WINDOWS
                OsFamily.MACOSX -> MACOS
                else -> LINUX
            }
    }
}
