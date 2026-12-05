package cox.cli

import cox.store.testkit.withHome
import fs.joinPath
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import kotlinx.io.files.Path
import platform.posix.getenv
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The surface a session is opened for decides what a plugin may contribute to it. */
class SurfaceNameTest {
    /** `--plain` is the terminal UI read line by line: a plugin's status, commands and keys stay, desktop parts go. */
    @Test
    fun thePlainTerminalOpensItsSessionAsTheTerminal() =
        withHome { root ->
            val scratch = Scratch(root)
            assertEquals(EXIT_OK, scratch.plugin("link", fixture("surfaces"), "--yes").exit)
            scratch.write(Path(scratch.cwd, "scenario.toml"), "[[turn]]\ntext = \"ok\"\n")

            val console = RecordingConsole()
            val environment =
                mapOf(
                    "COX_HOME" to scratch.home.toString(),
                    "HOME" to scratch.home.toString(),
                    "COX_PROVIDER" to "scripted",
                    "COX_SCENARIO" to "scenario.toml",
                )
            val lines = ArrayDeque(listOf("go"))
            val host = Host(console, environment, scratch.cwd, stdin = { lines.removeFirstOrNull() })
            val arguments = listOf("--plain", "--cwd", scratch.cwd.toString(), "--model", "scripted")

            assertEquals(EXIT_OK, runCli(arguments, host), console.err.joinToString("\n"))

            val shown = console.raw.toString() + console.out.joinToString("\n")
            assertTrue("unavailable on terminal: desktop." in shown, shown)
            assertTrue("unavailable on headless" !in shown, shown)
        }
}

@OptIn(ExperimentalForeignApi::class)
private fun fixture(id: String): String =
    joinPath(getenv(FIXTURES)?.toKString() ?: error("$FIXTURES is not set"), id).toString()

private const val FIXTURES = "COX_PLUGIN_FIXTURES"
