package cox.protocol

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val FENCE = "---"
private const val ID_PLACEHOLDER = "\"<id>\""

/** Reads an insta snapshot: a header between two fences, then the pretty-printed value. */
private fun snapshotBody(text: String): String {
    val lines = text.lines()
    check(lines.first() == FENCE) { "snapshot does not start with a header" }
    val end = lines.drop(1).indexOf(FENCE) + 2
    return lines.drop(end).joinToString("\n").trimEnd()
}

private val prettyJson =
    Json(CoxJson) {
        prettyPrint = true
        prettyPrintIndent = "  "
    }

class SnapshotWireTest {
    private val serializer = ListSerializer(Event.serializer())

    private val snapshots =
        ScenarioFixtures.files.filterKeys { it.endsWith(".events.snap") }.mapValues { snapshotBody(it.value) }

    @Test
    fun thereAreSnapshotsToCheck() {
        assertTrue(snapshots.isNotEmpty())
    }

    @Test
    fun everySnapshotDecodesAndEncodesBackToTheSameTree() {
        for ((name, body) in snapshots) {
            val original = Json.parseToJsonElement(body.replace(ID_PLACEHOLDER, "\"$FIXED_ULID\""))
            val events = CoxJson.decodeFromString(serializer, original.toString())
            assertEquals(original, CoxJson.encodeToJsonElement(serializer, events), name)
        }
    }

    @Test
    fun everySnapshotEncodesToTheSameText() {
        for ((name, body) in snapshots) {
            val events = CoxJson.decodeFromString(serializer, body.replace(ID_PLACEHOLDER, "\"$FIXED_ULID\""))
            val text = prettyJson.encodeToString(serializer, events).replace("\"$FIXED_ULID\"", ID_PLACEHOLDER)
            assertEquals(body, text, name)
        }
    }
}
