package cox.cli

import cox.config.userConfigPath
import cox.store.testkit.withHome
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** `cox config` end to end through the command line, from the archive's `main.rs` dispatch. */
class ConfigCommandTest {
    @Test
    fun setThenGetAndShowWithSources() =
        withHome { root ->
            val scratch = Scratch(root)
            val path = userConfigPath(scratch.home).toString()
            assertEquals(listOf(path), scratch.cox("config", "path").out)
            val set = scratch.cox("config", "set", "tiers.code.model", "claude-opus-5")
            assertEquals(EXIT_OK, set.exit, "${set.err}")
            assertEquals(listOf(path), set.out)
            assertEquals(listOf("claude-opus-5"), scratch.cox("config", "get", "tiers.code.model").out)
            val show = scratch.cox("config", "show", "--sources").out
            assertTrue("tiers.code.model = \"claude-opus-5\"  # user" in show, "$show")
            assertTrue("core.max_turns = 200  # default" in show, "$show")
        }

    @Test
    fun flagsAreTheTopLayer() =
        withHome { root ->
            val scratch = Scratch(root)
            assertEquals(listOf("m"), scratch.cox("--model", "m", "config", "get", "tiers.code.model").out)
            assertEquals(listOf("x"), scratch.cox("config", "get", "tiers.cheap.model", "--tier", "cheap=x").out)
            assertEquals(listOf("false"), scratch.cox("--no-mcp", "config", "get", "mcp.enabled").out)
            assertEquals(listOf("debug"), scratch.cox("-v", "config", "get", "core.log_level").out)
            assertEquals(listOf("trace"), scratch.cox("-vv", "config", "get", "core.log_level").out)
            assertEquals(listOf("2.5"), scratch.cox("--budget", "2.5", "config", "get", "budget.session_usd").out)
            val shown = scratch.cox("--model", "m", "config", "show", "--sources").out
            assertTrue("tiers.code.model = \"m\"  # flag" in shown, "$shown")
            assertEquals(
                listOf("from-env"),
                scratch
                    .cox(
                        "config",
                        "get",
                        "tiers.code.model",
                        environment =
                            mapOf("COX_TIERS_CODE_MODEL" to "from-env"),
                    ).out,
            )
        }

    @Test
    fun badValuesAndUnknownKeysFailWithTheKey() =
        withHome { root ->
            val scratch = Scratch(root)
            val missing = scratch.cox("config", "get", "core.typo")
            assertEquals(EXIT_FAILURE, missing.exit)
            assertEquals(listOf("Error: no such config key: core.typo"), missing.err)
            val range = scratch.cox("config", "set", "desktop.appearance.depth", "1.5")
            assertEquals(EXIT_FAILURE, range.exit)
            assertTrue(
                range.err.single().startsWith("Error: config error at desktop.appearance.depth: 1.5 is out of range"),
                "${range.err}",
            )
            assertTrue(!SystemFileSystem.exists(userConfigPath(scratch.home)))
            val budget = scratch.cox("--budget", "lots", "config", "path")
            assertEquals(EXIT_USAGE, budget.exit)
            assertEquals(
                "error: invalid value 'lots' for '--budget <USD>': invalid float literal",
                budget.err
                    .single()
                    .lines()
                    .first(),
            )
            val mode = scratch.cox("--mode", "chaos", "config", "path")
            assertEquals(EXIT_USAGE, mode.exit)
        }

    @Test
    fun aBrokenConfigStopsEveryCommand() =
        withHome { root ->
            val scratch = Scratch(root)
            scratch.write(userConfigPath(scratch.home), "[core]\nmax_turns = \"many\"\n")
            for (line in listOf(listOf("config", "path"), listOf("stats"))) {
                val ran = scratch.cox(line)
                assertEquals(EXIT_FAILURE, ran.exit, "$line")
                assertTrue(
                    ran.err.single().startsWith("Error: config error at core.max_turns: invalid type"),
                    "${ran.err}",
                )
            }
        }

    @Test
    fun aProjectGuardViolationIsAWarning() =
        withHome { root ->
            val scratch = Scratch(root)
            SystemFileSystem.createDirectories(Path(scratch.cwd, ".git"))
            scratch.write(Path(scratch.cwd, ".cox", "config.toml"), "[permissions]\nallow = [\"Bash\"]\n")
            val ran = scratch.cox("config", "get", "permissions.allow")
            assertEquals(listOf("[]"), ran.out)
            assertEquals(
                listOf("cox: warning: project config ignores permissions.allow = Bash (guard); using none"),
                ran.err,
            )
        }
}
