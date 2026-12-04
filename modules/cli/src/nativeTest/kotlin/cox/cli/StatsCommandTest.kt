package cox.cli

import cox.protocol.SessionId
import cox.store.testkit.withHome
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** `cox stats` as the command line reads it; what it prints is in [StatsTest]. */
class StatsCommandTest {
    @Test
    fun conflictsFailAndParseErrorsAreClaps() =
        withHome { root ->
            val scratch = Scratch(root)
            val id = SessionId.new().value
            val failures =
                mapOf(
                    listOf("--json", "--csv") to "Error: --json and --csv are mutually exclusive",
                    listOf("--session", id, "--day") to
                        "Error: --session cannot be combined with --day, --month or --project",
                    listOf("--session", "x") to "Error: invalid session id 'x'",
                    listOf("--project", "--cache") to
                        "Error: --project cannot be combined with --day, --month or --cache",
                )
            for ((arguments, message) in failures) {
                val ran = scratch.cox(listOf("stats") + arguments)
                assertEquals(EXIT_FAILURE, ran.exit, "$arguments")
                assertEquals(listOf(message), ran.err, "$arguments")
            }
            val usage =
                mapOf(
                    listOf("--session") to "error: a value is required for '--session <ID>' but none was supplied",
                    listOf("--weekly") to "error: unexpected argument '--weekly' found",
                )
            for ((arguments, message) in usage) {
                val ran = scratch.cox(listOf("stats") + arguments)
                assertEquals(EXIT_USAGE, ran.exit, "$arguments")
                assertTrue(ran.err.first().startsWith(message), "${ran.err}")
            }
        }

    @Test
    fun aProjectWithOrWithoutASlugAndAnEmptyLedger() =
        withHome { root ->
            val scratch = Scratch(root)
            for (arguments in listOf(listOf("--project"), listOf("--project", "cox"), listOf("--project", "--json"))) {
                val ran = scratch.cox(listOf("stats") + arguments)
                assertEquals(EXIT_OK, ran.exit, "$arguments: ${ran.err}")
            }
            assertEquals(listOf("No usage records found"), scratch.cox("stats", "--day").out)
        }
}
