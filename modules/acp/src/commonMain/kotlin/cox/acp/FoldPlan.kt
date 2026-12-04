package cox.acp

import cox.jsonrpc.text
import cox.protocol.CallId
import cox.protocol.CoxJson
import cox.protocol.Event
import cox.protocol.ItemId
import cox.protocol.ItemKind
import cox.protocol.Risk
import cox.protocol.TodoItem
import cox.protocol.TodoState
import cox.protocol.ToolCall
import cox.protocol.ToolResult
import cox.sanitize.sanitize
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

/**
 * The agent's plan as a `todo` result, which every surface already reads as a plan. One call per turn: a later plan
 * in the same turn finishes the same call again with the new list.
 */
internal class FoldPlan(
    private val agent: String,
) {
    private var call: CallId? = null

    /** A new turn gets its own plan call. */
    fun reset() {
        call = null
    }

    /** The events of one `plan` update with these [entries]. */
    fun plan(entries: List<JsonElement>): List<Event> {
        val items =
            entries.mapIndexed { i, entry ->
                val obj = entry as? JsonObject
                TodoItem((i + 1).toString(), sanitize(obj?.text("content").orEmpty()), state(obj?.text("status")))
            }
        val out = ArrayList<Event>()
        val id =
            call ?: CallId.new().also {
                val todo = ToolCall(it, TODO, JsonNull, Risk.READ_ONLY, "$agent plan")
                val item = ItemId.new()
                out += Event.ItemStarted(item, ItemKind.ToolCall(todo))
                out += Event.ToolCallRequested(todo)
                call = it
            }
        val visible = items.joinToString("\n") { it.text }
        val structured = CoxJson.encodeToJsonElement(ListSerializer(TodoItem.serializer()), items)
        val bytes = visible.encodeToByteArray().size.toLong()
        out += Event.ToolCallDone(id, ToolResult(true, visible, bytes = bytes, durationMs = 0, structured = structured))
        return out
    }

    private companion object {
        const val TODO = "todo"

        fun state(status: String?): TodoState =
            when (status) {
                ToolStatus.IN_PROGRESS -> TodoState.IN_PROGRESS
                ToolStatus.COMPLETED -> TodoState.DONE
                else -> TodoState.PENDING
            }
    }
}
