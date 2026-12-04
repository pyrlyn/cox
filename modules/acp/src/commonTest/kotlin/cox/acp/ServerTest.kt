package cox.acp

import cox.protocol.Attachment
import cox.protocol.CallId
import cox.protocol.Event
import cox.protocol.Risk
import cox.protocol.TaskId
import cox.protocol.ToolCall
import cox.protocol.ToolResult
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val COST_USD = 0.0042

// `\x89PNG\r\n\x1a\n` in base64.
private const val PNG = "iVBORw0KGgo="

private fun JsonObject.string(key: String): String = getValue(key).jsonPrimitive.content

private fun image(
    data: String,
    uri: String? = null,
): JsonObject =
    buildJsonObject {
        put("type", "image")
        put("data", data)
        put("mimeType", "image/png")
        uri?.let { put("uri", it) }
    }

class ServerTest {
    /** `TaskCreated` becomes a labelled `tool_call`, and the matching `TaskCompleted` completes the same id. */
    @Test
    fun acpReportsTaskCreatedAndCompleted() {
        val labels = HashMap<TaskId, String>()
        val task = TaskId.new()
        val created = taskCreatedUpdate(labels, task, "explore\u001b[31m: find x")
        assertEquals(Updates.TOOL_CALL, created.string(Updates.KIND))
        assertEquals(task.toString(), created.string("toolCallId"))
        assertEquals(ToolStatus.IN_PROGRESS, created.string("status"))
        val title = created.string("title")
        assertTrue(title.startsWith("task: explore"), title)
        assertFalse('\u001b' in title, "escape sequence not stripped: $title")
        assertEquals("explore: find x", labels[task])

        val completed = taskCompletedUpdate(task, COST_USD, exitCode = 1)
        assertEquals(Updates.TOOL_CALL_UPDATE, completed.string(Updates.KIND))
        assertEquals(task.toString(), completed.string("toolCallId"))
        assertEquals(ToolStatus.COMPLETED, completed.string("status"))
        val content =
            completed
                .getValue("content")
                .jsonArray
                .first()
                .jsonObject
                .getValue("content")
                .jsonObject
        val text = content.string("text")
        assertTrue("0.0042" in text && "exit 1" in text, text)
    }

    /**
     * A valid image block becomes an attachment, an invalid one a note naming why, and a `uri`-only image the
     * placeholder; the text blocks stay in order.
     */
    @Test
    fun promptPartsTurnImageBlocksIntoAttachments() {
        val prompt =
            listOf(
                textBlock("look"),
                image(PNG),
                image("aGVsbG8="),
                image("", uri = "https://x/y.png"),
            )
        val parts = promptParts(prompt)
        assertEquals(listOf(Attachment("image 1", "image/png", PNG)), parts.attachments)
        assertEquals(
            "look\n[image \"image 2\" dropped: not a PNG, JPEG, GIF or WebP image]\n" +
                "[unsupported content block: image by uri]",
            parts.text,
        )
    }

    /**
     * A delivered `TaskMessage` is an agent message prefixed with its sender's label; the parent's gets no prefix,
     * and a sender never seen created falls back to its bare id.
     */
    @Test
    fun acpReportsADeliveredTaskMessage() {
        val sibling = TaskId.new()
        val labels = mapOf(sibling to "explore-2")
        val update = taskMessageUpdate(labels, sibling, "ping‮evil")
        assertEquals(Updates.AGENT_MESSAGE, update.string(Updates.KIND))
        val text = update.getValue("content").jsonObject.string("text")
        assertTrue(text.startsWith("explore-2: ping"), text)
        assertFalse('‮' in text, "bidi override not stripped: $text")

        val plain = taskMessageUpdate(labels, null, "follow up")
        assertEquals(JsonPrimitive("follow up"), plain.getValue("content").jsonObject["text"])

        val unknown = TaskId.new()
        val bare = taskMessageUpdate(labels, unknown, "hi")
        assertEquals("$unknown: hi", bare.getValue("content").jsonObject.string("text"))
    }

    /** The plan comes from the todo tool's structured list, never from re-reading its text. */
    @Test
    fun todoPlanComesFromTheStructuredListNotTheText() {
        val calls = CallTable()
        val id = CallId.new()
        val call = ToolCall(id, "todo", JsonObject(emptyMap()), Risk.READ_ONLY, "todo")
        updatesFor(calls, Event.ToolCallRequested(call), "/")
        val structured =
            JsonArray(
                listOf(
                    buildJsonObject {
                        put("id", "1")
                        put("text", "read")
                        put("state", "done")
                    },
                    buildJsonObject {
                        put("id", "2")
                        put("text", "write")
                        put("state", "in_progress")
                    },
                ),
            )
        val result = ToolResult(true, "not a parseable list", bytes = 0, durationMs = 0, structured = structured)
        val plan = updatesFor(calls, Event.ToolCallDone(id, result), "/").last()
        assertEquals(Updates.PLAN, plan.string(Updates.KIND))
        val got =
            plan.getValue("entries").jsonArray.map {
                it.jsonObject.string("content") to
                    it.jsonObject.string("status")
            }
        assertEquals(listOf("read" to ToolStatus.COMPLETED, "write" to ToolStatus.IN_PROGRESS), got)
    }
}
