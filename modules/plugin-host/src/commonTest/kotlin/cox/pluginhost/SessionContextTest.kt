package cox.pluginhost

import cox.protocol.CallId
import cox.protocol.Event
import cox.protocol.ItemId
import cox.protocol.ItemKind
import cox.protocol.Risk
import cox.protocol.ToolCall
import cox.protocol.ToolResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** The archive's `context.rs` tests. */
class SessionContextTest {
    private fun done(
        call: CallId,
        visible: String,
    ) = Event.ToolCallDone(
        call,
        ToolResult(ok = true, visible = visible, bytes = visible.length.toLong(), durationMs = 1),
    )

    private fun call(
        name: String,
        input: JsonElement,
    ) = ToolCall(CallId.new(), name, input, Risk.READ_ONLY, name)

    private fun items(snapshot: JsonElement) = snapshot.jsonObject.getValue("items").jsonArray

    private fun JsonElement.field(name: String) = jsonObject.getValue(name).jsonPrimitive.content

    @Test
    fun theSnapshotIsRedactedOverTheAssembledText() {
        val context = SessionContext()
        val secret = "sk-abcdefghijklmnop"
        val bash = call("bash", JsonObject(mapOf("command" to JsonPrimitive("env"))))
        context.fold(Event.ItemStarted(ItemId.new(), ItemKind.ToolCall(bash)))
        context.fold(done(bash.id, "OPENAI_API_KEY=$secret\n"))
        // A secret split across two deltas is whole in the assembled text.
        val reply = ItemId.new()
        context.fold(Event.ItemStarted(reply, ItemKind.AssistantMessage("")))
        context.fold(Event.TextDelta(reply, "your key is sk-abcdefg"))
        context.fold(Event.TextDelta(reply, "hijklmnop, rotate it"))

        val snapshot = context.snapshot()

        assertFalse("sk-abcdefg" in snapshot.toString(), snapshot.toString())
        val items = items(snapshot)
        assertEquals(
            "tool_result",
            items[1].field("kind"),
        )
        assertEquals(
            "OPENAI_API_KEY=«redacted»\n",
            items[1].field("text"),
        )
        assertEquals(
            "your key is «redacted», rotate it",
            items[2].field("text"),
        )
    }

    @Test
    fun theSnapshotKeepsTheLastFiftyItemsAndTheTodoList() {
        val context = SessionContext()
        repeat(SessionContext.ITEMS + 5) {
            context.fold(Event.ItemStarted(ItemId.new(), ItemKind.UserMessage("m$it", emptyList())))
        }
        val list = """[{"id":"1","text":"t","state":"done"}]"""
        val todo =
            call(
                "todo",
                JsonObject(
                    mapOf(
                        "items" to
                            Json.parseToJsonElement(list),
                    ),
                ),
            )
        context.fold(Event.ItemStarted(ItemId.new(), ItemKind.ToolCall(todo)))
        context.fold(done(todo.id, "1 [x] t"))

        val snapshot = context.snapshot()

        assertEquals(SessionContext.ITEMS, items(snapshot).size)
        assertEquals(
            "m7",
            items(snapshot)[0].field("text"),
        )
        assertEquals(list, snapshot.jsonObject.getValue("todo").toString())
    }

    @Test
    fun anEmptySnapshotHasTheArchiveShape() {
        val env = HostEnv("t", granted = setOf("context"))

        assertEquals(
            """{"Ok":{"compactions":[],"cwd":null,"items":[],"model":null,"session":null,"tier":null,""" +
                """"todo":null,"usage":{"cache_read_tokens":0,"cache_write_tokens":0,"cost_usd":0.0,""" +
                """"input_tokens":0,"output_tokens":0}}}""",
            env.reply("cox_context", "cox_render", "null"),
        )
    }
}
