package cox.cli

import cox.config.parseToml
import cox.store.testkit.withHome
import kotlinx.io.files.Path
import kotlin.test.Test
import kotlin.test.assertEquals

// Where the archive kept the cases and the scenarios they name; the cases point from one to the other by a relative
// path, so the scratch tree keeps the archive's layout.
private const val CASES = "crates/cox/tests/cmd"
private const val SCENARIOS = "crates/cox-core/tests/scenarios"

/** The trycmd cases of `cox run -p`, the archive's and cox's own, run through the command line in a scratch home. */
class RunFixturesTest {
    private val cases =
        CmdFixtures.files
            .filterKeys { '/' !in it && it.endsWith(".toml") }
            .map { (name, text) -> TrycmdCase.of(name.removeSuffix(".toml"), parseToml(text, name)) }

    @Test
    fun everyVendoredCaseIsRun() {
        assertEquals(
            listOf("run_bad_format", "run_denied", "run_json", "run_stream_json", "run_text"),
            cases.map { it.name }.sorted(),
        )
    }

    @Test
    fun runText() = check("run_text")

    @Test
    fun runJson() = check("run_json")

    @Test
    fun runBadFormat() = check("run_bad_format")

    @Test
    fun runStreamJson() = check("run_stream_json")

    @Test
    fun runDenied() = check("run_denied")

    @Test
    fun everyOwnCaseHolds() {
        for (case in ownRunCases()) {
            withHome { root ->
                val cwd = Path(root, "work")
                writeTree(cwd, RunFixtures.files)
                run(case, cwd, Path(root, "home"))
            }
        }
    }

    private fun check(name: String) =
        withHome { root ->
            val case = cases.single { it.name == name }
            writeTree(Path(root, CASES), CmdFixtures.files)
            writeTree(Path(root, SCENARIOS), ScenarioFixtures.files.filterKeys { it.endsWith(".toml") })
            val cwd =
                if (case.sandbox) {
                    Path(root, "sandbox", name).also { writeTree(it, inputs(name, ".in")) }
                } else {
                    Path(root, CASES)
                }
            run(case, cwd, Path(root, "home"))
            if (case.sandbox) assertEquals(inputs(name, ".out"), filesUnder(cwd), "the folder $name leaves")
        }

    private suspend fun run(
        case: TrycmdCase,
        cwd: Path,
        home: Path,
    ) {
        val environment =
            mapOf("COX_HOME" to home.toString(), "HOME" to home.toString(), "COX_PROVIDER" to "scripted") + case.env
        val console = RecordingConsole()
        case.check(runCli(case.args, Host(console, environment, cwd)), console)
    }

    private fun inputs(
        name: String,
        suffix: String,
    ): Map<String, String> {
        val prefix = "$name$suffix/"
        return CmdFixtures.files.filterKeys { it.startsWith(prefix) }.mapKeys { it.key.removePrefix(prefix) }
    }
}
