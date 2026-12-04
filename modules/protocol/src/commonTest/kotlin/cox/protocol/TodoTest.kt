package cox.protocol

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TodoTest {
    private fun result(structured: String?): ToolResult =
        ToolResult(
            ok = true,
            visible = "",
            bytes = 0,
            durationMs = 0,
            structured = structured?.let { Json.parseToJsonElement(it) },
        )

    @Test
    fun todoListReadsTheStructuredPayload() {
        val result = result("""[{"id": "1", "text": "a", "state": "in_progress"}]""")
        assertEquals(listOf(TodoItem("1", "a", TodoState.IN_PROGRESS)), result.todoList())
    }

    @Test
    fun aPayloadThatIsNoTodoListReadsAsNone() {
        assertNull(result(null).todoList())
        assertNull(result("""{"items": []}""").todoList())
        assertNull(result("""[{"id": "1", "text": "a", "state": "later"}]""").todoList())
    }
}
