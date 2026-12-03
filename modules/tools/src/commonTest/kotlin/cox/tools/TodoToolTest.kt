package cox.tools

import cox.protocol.Concurrency
import cox.protocol.Risk
import cox.protocol.ToolError
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

private fun item(
    id: String,
    text: String,
    state: String,
): JsonObject =
    buildJsonObject {
        put("id", id)
        put("text", text)
        put("state", state)
    }

private fun list(vararg items: JsonObject): JsonElement = buildJsonObject { put("items", JsonArray(items.toList())) }

class TodoToolTest {
    private val tool = TodoTool()

    @Test
    fun todoRendersListAndSetsStructured() =
        runTest {
            val out = tool.output(list(item("1", "write tests", "in_progress"), item("2", "ship it", "pending")))

            assertFalse(out.isError)
            assertTrue("write tests" in out.text)
            assertEquals("[~] 1: write tests\n[ ] 2: ship it", out.text)
            val structured = assertIs<JsonArray>(out.structured)
            assertEquals(2, structured.size)
            assertEquals(JsonPrimitive("in_progress"), (structured[0] as JsonObject)["state"])
        }

    @Test
    fun todoRejectsDuplicateIds() =
        runTest {
            val error = tool.failure(list(item("1", "a", "pending"), item("1", "b", "done")))

            assertEquals(ToolError.Denied("duplicate todo id \"1\""), error)
        }

    @Test
    fun todoRejectsBadState() =
        runTest {
            val error = tool.failure(list(item("1", "a", "later")))

            assertEquals(
                ToolError.Denied("invalid state \"later\" for todo \"1\": must be pending, in_progress, or done"),
                error,
            )
        }

    @Test
    fun todoRejectsAMissingOrNonArrayItemsField() =
        runTest {
            val missing = ToolError.Denied("missing or non-array \"items\" field")

            assertEquals(missing, tool.failure(buildJsonObject {}))
            assertEquals(missing, tool.failure(buildJsonObject { put("items", "x") }))
        }

    @Test
    fun todoRejectsAnItemWithoutAStringField() =
        runTest {
            val noText = buildJsonObject { put("items", buildJsonArray { add(buildJsonObject { put("id", "1") }) }) }

            assertEquals(ToolError.Denied("missing or non-string \"state\" field"), tool.failure(noText))
        }

    @Test
    fun todoAdvertisesItsSpec() {
        val spec = tool.spec

        assertEquals("todo", spec.name)
        assertEquals(Risk.READ_ONLY, spec.risk)
        assertEquals(Concurrency.PARALLEL, spec.concurrency)
        assertFalse(spec.deferred)
        val schema = spec.inputSchema as JsonObject
        assertEquals(JsonArray(listOf(JsonPrimitive("items"))), schema["required"])
        assertEquals("todo", tool.subject(buildJsonObject {}))
    }
}
