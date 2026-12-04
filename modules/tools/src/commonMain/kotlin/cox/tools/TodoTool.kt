package cox.tools

import cox.protocol.Concurrency
import cox.protocol.CoxJson
import cox.protocol.Risk
import cox.protocol.TodoItem
import cox.protocol.TodoState
import cox.protocol.Tool
import cox.protocol.ToolCx
import cox.protocol.ToolOutput
import cox.protocol.ToolSpec
import cox.protocol.denied
import cox.protocol.field
import cox.protocol.strField
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

private const val NAME = "todo"

private const val DESCRIPTION =
    "Report the current task list so progress is visible in the TUI. " +
        "Pass the full list every time (this replaces the previous list, it does not merge). " +
        "Each item needs a unique `id`, a short `text`, and a `state` of " +
        "\"pending\", \"in_progress\", or \"done\". " +
        "Errors this tool may return: " +
        "`denied: missing or non-array \"items\" field`, " +
        "`denied: duplicate todo id \"<id>\"`, " +
        "`denied: invalid state \"<state>\" for todo \"<id>\": must be pending, in_progress, or done`."

// The name each state has in the input and in the structured payload, which `TodoItem` is serialized as.
private val TodoState.wire: String
    get() = CoxJson.encodeToJsonElement(TodoState.serializer(), this).jsonPrimitive.content

private val TodoState.mark: String
    get() =
        when (this) {
            TodoState.PENDING -> " "
            TodoState.IN_PROGRESS -> "~"
            TodoState.DONE -> "x"
        }

private fun itemSchema(): JsonObject =
    buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("id") { put("type", "string") }
            putJsonObject("text") { put("type", "string") }
            putJsonObject("state") {
                put("type", "string")
                putJsonArray("enum") { TodoState.entries.forEach { add(it.wire) } }
            }
        }
        putJsonArray("required") {
            add("id")
            add("text")
            add("state")
        }
    }

private fun inputSchema(): JsonObject =
    buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("items") {
                put("type", "array")
                put("description", "The full todo list, replacing any previous list.")
                put("items", itemSchema())
            }
        }
        putJsonArray("required") { add("items") }
    }

// The order of the checks is part of the contract: the model reads whichever message comes first.
private fun parseItems(input: JsonElement): List<TodoItem> {
    val array = input.field("items") as? JsonArray ?: throw denied("missing or non-array \"items\" field")
    val seen = HashSet<String>()
    return array.map { parseItem(it, seen) }
}

private fun parseItem(
    item: JsonElement,
    seen: MutableSet<String>,
): TodoItem {
    val id = item.strField("id")
    if (!seen.add(id)) throw denied("duplicate todo id \"$id\"")
    val wire = item.strField("state")
    val state =
        TodoState.entries.firstOrNull { it.wire == wire }
            ?: throw denied("invalid state \"$wire\" for todo \"$id\": must be pending, in_progress, or done")
    return TodoItem(id, item.strField("text"), state)
}

private fun render(items: List<TodoItem>): String =
    items.joinToString("\n") {
        "[${it.state.mark}] ${it.id}: ${it.text}"
    }

private fun structured(items: List<TodoItem>): JsonElement =
    CoxJson.encodeToJsonElement(ListSerializer(TodoItem.serializer()), items)

/**
 * `todo`: a structured task list the model reports progress through. It touches no file or network, so its only
 * job is validating the list and handing every surface the list as data in [ToolOutput.structured].
 */
public class TodoTool : Tool {
    override val spec: ToolSpec =
        ToolSpec(
            name = NAME,
            description = DESCRIPTION,
            inputSchema = inputSchema(),
            deferred = false,
            risk = Risk.READ_ONLY,
            concurrency = Concurrency.PARALLEL,
        )

    override fun subject(input: JsonElement): String = NAME

    override suspend fun call(
        input: JsonElement,
        cx: ToolCx,
    ): ToolOutput {
        val items = parseItems(input)
        return ToolOutput(text = render(items), isError = false, structured = structured(items))
    }
}
