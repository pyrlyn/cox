package cox.cli

import cox.store.testkit.withHome
import kotlinx.io.files.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// Where the archive kept the cases and the scenarios they name; the cases point from one to the other by a relative
// path, so the scratch tree keeps the archive's layout.
private const val CASES = "crates/cox/tests/cmd"
private const val SCENARIOS = "crates/cox-core/tests/scenarios"

/** The archive's trycmd cases of `cox run -p`, each run through the command line in a scratch home. */
class RunFixturesTest {
    private val cases =
        CmdFixtures.files
            .filterKeys { '/' !in it && it.endsWith(".toml") }
            .map { (name, text) -> TrycmdCase.parse(name, text) }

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
            val home = Path(root, "home")
            val environment =
                mapOf("COX_HOME" to home.toString(), "HOME" to home.toString(), "COX_PROVIDER" to "scripted") +
                    case.env
            val console = RecordingConsole()
            val exit = runCli(case.args, Host(console, environment, cwd))
            val stdout = console.out.joinToString("") { "$it\n" }
            val stderr = console.err.joinToString("") { "$it\n" }
            assertEquals(case.expected.code, exit, "exit code of $name; stderr:\n$stderr")
            case.expected.stdout?.let {
                assertTrue(
                    trycmdMatches(it, stdout),
                    "stdout of $name:\n$stdout\nwanted:\n$it",
                )
            }
            case.expected.stderr?.let {
                assertTrue(
                    trycmdMatches(it, stderr),
                    "stderr of $name:\n$stderr\nwanted:\n$it",
                )
            }
            if (case.sandbox) assertEquals(inputs(name, ".out"), filesUnder(cwd), "the folder $name leaves")
        }

    private fun inputs(
        name: String,
        suffix: String,
    ): Map<String, String> {
        val prefix = "$name$suffix/"
        return CmdFixtures.files.filterKeys { it.startsWith(prefix) }.mapKeys { it.key.removePrefix(prefix) }
    }
}
