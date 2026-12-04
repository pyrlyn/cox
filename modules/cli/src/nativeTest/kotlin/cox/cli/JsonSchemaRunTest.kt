package cox.cli

import cox.store.testkit.withHome
import kotlinx.io.files.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

private const val SCHEMA = """{"type":"object","required":["ok"],"properties":{"ok":{"type":"boolean"}}}"""

/** `cox run --json-schema` end to end on the scripted provider: the three outcomes T67.11 names. */
class JsonSchemaRunTest {
    private fun run(
        root: Path,
        vararg answers: String,
    ): Ran {
        val scratch = Scratch(root)
        scratch.write(Path(scratch.cwd, "schema.json"), SCHEMA)
        scratch.write(Path(scratch.cwd, "scenario.toml"), answers.joinToString("") { "[[turn]]\ntext = '$it'\n\n" })
        return scratch.cox(
            listOf("run", "-p", "hi", "--output-format", "json", "--json-schema", "schema.json"),
            mapOf("COX_PROVIDER" to "scripted", "COX_SCENARIO" to "scenario.toml"),
        )
    }

    private fun Ran.field(key: String) = (Json.parseToJsonElement(out.single()) as JsonObject)[key]

    @Test
    fun anAnswerThatMatchesTheFirstTimeTakesOneTurn() =
        withHome { root ->
            val ran = run(root, """{"ok":true}""")
            assertEquals(EXIT_OK, ran.exit, ran.err.toString())
            assertEquals(JsonPrimitive(1), ran.field("turns"))
            assertEquals(emptyList(), ran.err)
        }

    @Test
    fun anAnswerThatMatchesAfterOneRetryPasses() =
        withHome { root ->
            val ran = run(root, "sure, here it is", """{"ok":false}""")
            assertEquals(EXIT_OK, ran.exit, ran.err.toString())
            assertEquals(JsonPrimitive(2), ran.field("turns"))
            assertEquals(JsonPrimitive("""{"ok":false}"""), ran.field("result"))
        }

    @Test
    fun twoMismatchesFailTheRunAndPrintTheErrors() =
        withHome { root ->
            val ran = run(root, "no", """{"ok":"yes"}""")
            assertEquals(EXIT_FAILURE, ran.exit)
            assertEquals(JsonPrimitive(EXIT_FAILURE), ran.field("exit_code"))
            assertEquals("Error: the answer does not match --json-schema after one retry:", ran.err.first())
            assertEquals(2, ran.err.size, ran.err.toString())
        }

    @Test
    fun aSchemaThatIsNoJsonIsRefusedBeforeAnyTurn() =
        withHome { root ->
            val scratch = Scratch(root)
            scratch.write(Path(scratch.cwd, "schema.json"), "{ not json")
            val ran =
                scratch.cox(
                    listOf("run", "-p", "hi", "--json-schema", "schema.json"),
                    mapOf("COX_PROVIDER" to "scripted", "COX_SCENARIO" to "missing.toml"),
                )
            assertEquals(EXIT_FAILURE, ran.exit)
            assertEquals(true, ran.err.single().startsWith("Error: --json-schema schema.json: "), ran.err.toString())
        }
}
