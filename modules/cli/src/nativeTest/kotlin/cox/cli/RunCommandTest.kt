package cox.cli

import cox.store.testkit.withHome
import kotlinx.io.files.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val TWO_CALLS = """
[[turn]]
text = "writing"
tool_calls = [{ name = "write", input = { path = "a.txt", content = "x" } }]

[[turn]]
text = "done"
"""

private const val HELLO = """
[[turn]]
text = "hello again"
"""

/** `cox run` beyond the archive's trycmd cases: its flags, the stdin prompt and the approvals driver. */
class RunCommandTest {
    private fun Scratch.scripted(
        scenario: String,
        vararg arguments: String,
        stdin: List<String> = emptyList(),
    ): Ran {
        write(Path(cwd, "scenario.toml"), scenario)
        val lines = ArrayDeque(stdin)
        val console = RecordingConsole()
        val environment =
            mapOf(
                "COX_HOME" to home.toString(),
                "HOME" to home.toString(),
                "COX_PROVIDER" to "scripted",
                "COX_SCENARIO" to "scenario.toml",
            )
        val exit =
            runBlockingTest {
                runCli(
                    arguments.toList(),
                    Host(console, environment, cwd, stdin = { lines.removeFirstOrNull() }),
                )
            }
        return Ran(exit, console.out, console.err)
    }

    private fun Ran.summary(): JsonObject = Json.parseToJsonElement(out.single()) as JsonObject

    // The archive parsed `--max-turns` and never applied it; here it is `core.max_turns` for the run.
    @Test
    fun maxTurnsCapsTheProviderCallsOfTheRun() =
        withHome { root ->
            val ran =
                Scratch(
                    root,
                ).scripted(TWO_CALLS, "run", "-p", "hi", "--output-format", "json", "--max-turns", "1")
            val summary = ran.summary()
            assertEquals("""{"type":"max_turns"}""", summary["stop"].toString(), ran.err.toString())
            assertEquals(JsonPrimitive(1), summary["turns"])
        }

    @Test
    fun theStdinPromptIsTheFirstLineAsAJsonString() =
        withHome { root ->
            val ran = Scratch(root).scripted(HELLO, "run", "--prompt-stdin", stdin = listOf("\"hi\\nthere\""))
            assertEquals(EXIT_OK, ran.exit, ran.err.toString())
            assertEquals(listOf("hello again"), ran.out)
        }

    @Test
    fun aStdinPromptThatIsNoJsonStringIsRefused() =
        withHome { root ->
            val ran = Scratch(root).scripted(HELLO, "run", "--prompt-stdin", stdin = listOf("hi"))
            assertEquals(EXIT_FAILURE, ran.exit)
            assertEquals(listOf("Error: --prompt-stdin: the first stdin line must be a JSON string"), ran.err)
        }

    @Test
    fun anAskNobodyAnswersIsDeniedAfterTheHooksTimeout() =
        withHome { root ->
            val ran =
                Scratch(
                    root,
                ).scripted(TWO_CALLS, "--approve", "on-request", "run", "-p", "hi", "--output-format", "json")
            assertEquals(EXIT_DENIED, ran.exit, ran.err.toString())
            assertEquals(JsonPrimitive(1), ran.summary()["denied"])
        }

    @Test
    fun continuePicksUpTheLatestSessionOfTheFolder() =
        withHome { root ->
            val scratch = Scratch(root)
            val first = scratch.scripted(HELLO, "run", "-p", "hi", "--output-format", "json").summary()
            val again = scratch.scripted(HELLO, "run", "-p", "more", "--continue", "--output-format", "json").summary()
            assertEquals(first["session"]?.jsonPrimitive, again["session"]?.jsonPrimitive)
        }

    @Test
    fun aMalformedResumeIdIsRefused() =
        withHome { root ->
            val ran = Scratch(root).scripted(HELLO, "run", "-p", "hi", "--resume", "nope")
            assertEquals(EXIT_FAILURE, ran.exit)
            assertEquals(listOf("Error: invalid session id 'nope'"), ran.err)
        }

    @Test
    fun withoutAPromptRunSaysWhatItNeeds() =
        withHome { root ->
            val ran = Scratch(root).scripted(HELLO, "run")
            assertEquals(EXIT_FAILURE, ran.exit)
            assertTrue(ran.err.single().startsWith("Error: `cox run` needs a prompt"), ran.err.toString())
        }

    @Test
    fun aMissingScenarioIsAnError() =
        withHome { root ->
            val scratch = Scratch(root)
            val console = RecordingConsole()
            val environment = mapOf("COX_HOME" to scratch.home.toString(), "COX_PROVIDER" to "scripted")
            val exit = runBlockingTest { runCli(listOf("run", "-p", "hi"), Host(console, environment, scratch.cwd)) }
            assertEquals(EXIT_FAILURE, exit)
            assertEquals(listOf("Error: bad request: COX_SCENARIO is required when COX_PROVIDER=scripted"), console.err)
        }
}
