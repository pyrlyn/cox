package cox.acp

import cox.protocol.CallId
import cox.protocol.Event
import cox.protocol.Risk
import cox.protocol.StopReason
import cox.protocol.TodoItem
import cox.protocol.TodoState
import cox.protocol.ToolCall
import cox.protocol.todoList
import kotlinx.io.files.Path
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// `Event` to ACP `session/update`: agent message and thought chunks, tool call start and finish with locations, and
// the `todo` plan. Pure over one event plus the call table the forwarder keeps; approvals travel the permission
// request in the prompt driver, never as updates.

/** Remembers each live call's name between `ToolCallRequested` and `ToolCallDone`, which carries only an id. */
public class CallTable {
    private val names = HashMap<CallId, String>()

    /** Records a requested call; returns its update, with locations for a file-shaped call. */
    internal fun requested(
        call: ToolCall,
        cwd: String,
    ): List<JsonObject> {
        names[call.id] = call.name
        val locations = locationsFor(call.name, call.subject, cwd)
        val update =
            update(Updates.TOOL_CALL) {
                put("toolCallId", call.id.toString())
                put("title", call.subject)
                put("kind", kindFor(call.name, call.risk))
                put("status", ToolStatus.IN_PROGRESS)
                if (locations.isNotEmpty()) {
                    put(
                        "locations",
                        JsonArray(
                            locations.map { path ->
                                buildJsonObject { put("path", path) }
                            },
                        ),
                    )
                }
                put("rawInput", call.input)
            }
        return listOf(update)
    }

    /** Forgets a finished call; its name, or `""` for a call it never saw start. */
    internal fun finished(id: CallId): String = names.remove(id).orEmpty()
}

/** The ACP status names of a tool call. */
internal object ToolStatus {
    const val PENDING = "pending"
    const val IN_PROGRESS = "in_progress"
    const val COMPLETED = "completed"
    const val FAILED = "failed"
}

/** The updates one [event] stands for. `todo` results also become a `plan`; approvals map to nothing here. */
public fun updatesFor(
    calls: CallTable,
    event: Event,
    cwd: String,
): List<JsonObject> =
    when (event) {
        is Event.TextDelta -> listOf(chunk(Updates.AGENT_MESSAGE, event.item.toString(), event.text))

        is Event.ThinkingDelta -> listOf(chunk(Updates.AGENT_THOUGHT, event.item.toString(), event.text))

        is Event.ToolCallRequested -> calls.requested(event.call, cwd)

        // Streaming output would send one update per delta; the finished call's update carries the result.
        is Event.ToolCallOutput -> emptyList()

        is Event.ToolCallDone -> done(calls, event)

        else -> emptyList()
    }

private fun chunk(
    kind: String,
    item: String,
    text: String,
): JsonObject =
    update(kind) {
        put("content", textBlock(text))
        put("messageId", item)
    }

private fun done(
    calls: CallTable,
    event: Event.ToolCallDone,
): List<JsonObject> {
    val name = calls.finished(event.callId)
    val result = event.result
    val finished =
        update(Updates.TOOL_CALL_UPDATE) {
            put("toolCallId", event.callId.toString())
            put("status", if (result.ok) ToolStatus.COMPLETED else ToolStatus.FAILED)
            put("content", textContent(result.visible))
        }
    val plan = if (name == TODO && result.ok) result.todoList()?.let(::planFrom) else null
    return listOfNotNull(finished, plan)
}

/** cox's stop reasons as ACP's. Budget and error have no counterpart: the driver sends the detail and says refusal. */
public fun mapStop(stop: StopReason): String =
    when (stop) {
        StopReason.EndTurn -> "end_turn"
        StopReason.MaxTurns -> "max_turn_requests"
        StopReason.Interrupted -> "cancelled"
        StopReason.Budget, is StopReason.Refusal, StopReason.Error -> "refusal"
    }

/** The final message chunk for a stop that carries detail, if any. */
public fun stopDetail(stop: StopReason): String? =
    when (stop) {
        is StopReason.Refusal -> stop.detail
        StopReason.Budget -> "budget limit reached"
        StopReason.Error -> "turn failed"
        else -> null
    }

private const val TODO = "todo"
private const val MCP_PREFIX = "mcp__"

private fun kindFor(
    name: String,
    risk: Risk,
): String =
    when {
        name == "read" -> "read"
        name in EDITS -> "edit"
        name == "grep" || name == "glob" -> "search"
        name == "bash" -> "execute"
        name == TODO -> "think"
        name == "web_fetch" || name == "web-fetch" -> "fetch"
        name.startsWith(MCP_PREFIX) -> "other"
        else -> riskKind(risk)
    }

private fun riskKind(risk: Risk): String =
    when (risk) {
        Risk.READ_ONLY -> "read"
        Risk.WRITE -> "edit"
        Risk.EXEC -> "execute"
        Risk.DESTRUCTIVE -> "delete"
    }

private val EDITS = setOf("edit", "write", "apply_patch")
private val FILE_SHAPED = EDITS + "read"

/** Absolute file locations for a file-shaped call, so a client can follow along; anything else gets none. */
private fun locationsFor(
    name: String,
    subject: String,
    cwd: String,
): List<String> =
    if (name !in FILE_SHAPED || subject.isEmpty()) {
        emptyList()
    } else {
        listOf(if (Path(subject).isAbsolute) subject else Path(cwd, subject).toString())
    }

/** The `todo` tool's structured list as a `plan`; an empty list is no plan. */
private fun planFrom(items: List<TodoItem>): JsonObject? {
    if (items.isEmpty()) return null
    val entries =
        items.map {
            buildJsonObject {
                put("content", it.text)
                put("priority", "medium")
                put("status", planStatus(it.state))
            }
        }
    return update(Updates.PLAN) { put("entries", JsonArray(entries)) }
}

private fun planStatus(state: TodoState): String =
    when (state) {
        TodoState.DONE -> ToolStatus.COMPLETED
        TodoState.IN_PROGRESS -> ToolStatus.IN_PROGRESS
        TodoState.PENDING -> ToolStatus.PENDING
    }
