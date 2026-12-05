package cox.cli

import cli.Settings
import cli.help
import cox.store.testkit.withHome
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The root of the command line: version, help, usage errors and the flag layer. */
class CliTest {
    @Test
    fun versionFlagsPrintTheBuildVersion() =
        withHome { root ->
            for (flag in listOf("--version", "-V")) {
                val ran = Scratch(root).cox(flag)
                assertEquals(EXIT_OK, ran.exit)
                assertEquals(listOf("cox $COX_VERSION"), ran.out)
                assertEquals(emptyList(), ran.err)
            }
        }

    @Test
    fun helpFlagsPrintTheHelp() =
        withHome { root ->
            val short = help(coxCommand(), emptyList(), Settings(BIN)).removeSuffix("\n")
            val long = help(coxCommand(), emptyList(), Settings(BIN), long = true).removeSuffix("\n")
            for ((arguments, expected) in listOf(
                listOf("-h") to short,
                listOf("--help") to long,
            )) {
                val ran = Scratch(root).cox(arguments)
                assertEquals(EXIT_OK, ran.exit, "$arguments")
                assertEquals(listOf(expected), ran.out, "$arguments")
            }
            assertTrue(
                short.startsWith("cox — a modular terminal coding agent\n\nUsage: cox [OPTIONS] [PROMPT] [COMMAND]"),
                short,
            )
        }

    @Test
    fun anUnknownArgumentIsAClapUsageError() =
        withHome { root ->
            val ran = Scratch(root).cox("--frobnicate")
            assertEquals(EXIT_USAGE, ran.exit)
            assertEquals(emptyList(), ran.out)
            assertTrue(ran.err.first().startsWith("error: unexpected argument '--frobnicate' found"), "${ran.err}")
        }

    @Test
    fun aBareCoxWithoutATerminalSaysWhatToUseInstead() =
        withHome { root ->
            // A bare `cox` opens the terminal UI. A test has no terminal on stdin, and Windows has no terminal UI
            // yet; either way the line points at `cox run -p`.
            for (arguments in listOf(emptyList(), listOf("hello"))) {
                val ran = Scratch(root).cox(arguments)
                assertEquals(EXIT_FAILURE, ran.exit)
                assertTrue(ran.err.single().startsWith("Error: the interactive terminal UI "), "${ran.err}")
                assertTrue(ran.err.single().endsWith("use `cox run -p`"), "${ran.err}")
            }
        }

    /** Ported from `config_every_flag_has_a_config_key`. */
    @Test
    fun everyFlagHasAConfigKey() {
        val excluded = setOf("help", "version", "json", "verbose", "on", "prompt-stdin")
        val missing =
            coxCommand()
                .args
                .filter { !it.positional }
                .mapNotNull { it.long }
                .filter { it !in excluded && it !in FLAG_KEYS }
        assertEquals(emptyList(), missing)
    }

    @Test
    fun aBareProjectFlagGetsAnEmptyValue() {
        assertEquals(listOf("stats", "--project="), withProjectValue(listOf("stats", "--project")))
        assertEquals(listOf("stats", "--project=", "--json"), withProjectValue(listOf("stats", "--project", "--json")))
        assertEquals(listOf("stats", "--project", "cox"), withProjectValue(listOf("stats", "--project", "cox")))
        assertEquals(listOf("--", "--project"), withProjectValue(listOf("--", "--project")))
        // `cox plugin enable --project` is a plain flag, never a slug.
        val enable = listOf("plugin", "enable", "demo", "--project")
        assertEquals(enable, withProjectValue(enable))
    }

    @Test
    fun verboseCountsEveryV() {
        assertEquals(0, verbosity(listOf("config", "show")))
        assertEquals(1, verbosity(listOf("-v", "config")))
        assertEquals(2, verbosity(listOf("-vv")))
        assertEquals(2, verbosity(listOf("--verbose", "-v")))
        assertEquals(0, verbosity(listOf("--", "-v")))
    }
}
