package cox.cli

import cli.CompletionShell
import cox.store.testkit.withHome
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** `cox completions <shell>` (#88): every shell the kit writes, with no config read and no state made. */
class CompletionsTest {
    @Test
    fun everyShellGetsAScriptWithoutLoadingConfigOrCreatingState() =
        withHome { root ->
            val scratch = Scratch(root)
            // A broken config stops every other command; completions never read it.
            scratch.write(Path(scratch.home, "config.toml"), "this is not toml = = =")
            for (shell in CompletionShell.entries) {
                val ran = scratch.cox(COMPLETIONS, shell.id)
                assertEquals(EXIT_OK, ran.exit, "${shell.id}: ${ran.err}")
                val script = ran.out.joinToString("\n")
                assertTrue("cox" in script && "--model" in script, shell.id)
                assertEquals(emptyList(), ran.err, shell.id)
            }
            assertFalse(SystemFileSystem.exists(Path(scratch.home, "cox.db")), "no store is created")
        }

    @Test
    fun aMissingOrUnknownShellIsAUsageError() =
        withHome { root ->
            for (arguments in listOf(listOf(COMPLETIONS), listOf(COMPLETIONS, "tcsh"))) {
                val ran = Scratch(root).cox(arguments)
                assertEquals(EXIT_USAGE, ran.exit, "$arguments")
                assertEquals(emptyList(), ran.out, "$arguments")
            }
        }
}
