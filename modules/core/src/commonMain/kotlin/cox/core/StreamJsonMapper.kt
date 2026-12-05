package cox.core

import cox.protocol.CallId
import cox.protocol.CoreError
import cox.protocol.Event
import cox.protocol.ItemId
import cox.protocol.ItemKind
import cox.protocol.Level
import cox.protocol.Risk
import cox.protocol.StopReason
import cox.protocol.ToolCall
import cox.protocol.ToolResult
import cox.protocol.TurnId
import cox.sanitize.DisplayWidth
import cox.sanitize.sanitize
import cox.sanitize.truncate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * Turns each line an external agent's `stream-json` mode prints (Cursor's `agent -p --output-format stream-json`)
 * into the events cox's own loop emits for the same thing, so every surface shows the agent's run as it shows a child
 * session's. Pure: the driver that spawns the CLI feeds its stdout here one line at a time. Only the documented shapes
 * are mapped; anything else is a warning notice, never an error, because a CLI release that adds an event must not
 * fail the turn.
 *
 * Text this mapper composes from the raw line (notices, the error message) and a call's output, whose contract is
 * "already sanitized", pass [sanitize]; item text stays raw, like a model's, and is sanitized where it is drawn.
 */
public class StreamJsonMapper(
    private val turn: TurnId,
    /** The agent's name, reported on [CoreError.ExternalAgent]. */
    private val agent: String,
) {
    // Open calls by the CLI's `call_id`, so `completed` closes the item `started` opened.
    private val open = HashMap<String, Pair<ItemId, CallId>>()

    /** The events one stdout line stands for; none for a blank or `user` line (cox recorded the prompt already). */
    public fun mapLine(line: String): List<Event> {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return emptyList()
        val value = runCatching { Json.parseToJsonElement(trimmed) }.getOrNull() as? JsonObject
        return value?.let { map(it) } ?: listOf(unrecognised(trimmed))
    }

    private fun map(value: JsonObject): List<Event>? {
        val type = value.str("type") ?: return null
        val subtype = value.str("subtype")
        return when {
            type == "system" && subtype == "init" -> listOf(init(value))
            type == "user" -> emptyList()
            type == "assistant" -> assistant(value)
            type == "tool_call" && subtype == "started" -> tool(value)?.let { openCall(it) }
            type == "tool_call" && subtype == "completed" -> completed(value)
            type == "result" -> result(value)
            else -> null
        }
    }

    private fun init(value: JsonObject): Event {
        val model = value.str("model") ?: UNKNOWN
        val mode = value.str("permissionMode") ?: UNKNOWN
        return Event.Notice(Level.INFO, sanitize("external agent: model $model, permission mode $mode"))
    }

    private fun openCall(call: Tool): List<Event> {
        val item = ItemId.new()
        // cox cannot classify another agent's tool and decides nothing on it here, so it records the conservative
        // "runs something" class.
        val request = ToolCall(CallId.new(), call.name, call.input, Risk.EXEC, subject = "")
        open[call.id] = item to request.id
        // Surfaces draw a call from `ToolCallRequested`, the rollout keeps the item: the native loop emits both.
        return listOf(Event.ItemStarted(item, ItemKind.ToolCall(request)), Event.ToolCallRequested(request))
    }

    private fun completed(value: JsonObject): List<Event>? {
        val call = tool(value) ?: return null
        // A `completed` with no `started` still becomes one whole item.
        val events = if (call.id in open) mutableListOf() else openCall(call).toMutableList()
        val (item, callId) = open.getValue(call.id)
        open.remove(call.id)
        val visible =
            when (val result = call.result) {
                null, JsonNull -> ""
                is JsonPrimitive -> if (result.isString) result.content else result.toString()
                else -> result.toString()
            }
        if (visible.isNotEmpty()) events += Event.ToolCallOutput(callId, sanitize(visible))
        // The documented shape carries no success flag, so a completed call counts as ok; its text says what happened.
        val result =
            ToolResult(ok = true, visible = visible, bytes = visible.encodeToByteArray().size.toLong(), durationMs = 0)
        events += Event.ToolCallDone(callId, result)
        events += Event.ItemDone(item)
        return events
    }

    private fun result(value: JsonObject): List<Event>? {
        val failed = (value["is_error"] as? JsonPrimitive)?.booleanOrNull ?: return null
        // Its own variant: the agent stands for a whole child session, not cox's provider call, so its failure must
        // never be classified or retried as a provider's.
        val error = CoreError.ExternalAgent(agent, sanitize(value.str("result") ?: "no detail"))
        return if (failed) {
            listOf(Event.Error(error, fatal = false), Event.TurnDone(turn, StopReason.Error))
        } else {
            listOf(Event.TurnDone(turn, StopReason.EndTurn))
        }
    }

    private fun unrecognised(line: String): Event {
        // One more than the quote, for the ellipsis a longer line ends in.
        val shown = truncate(sanitize(line), QUOTE_CHARS + 1, ELLIPSIS, CODE_POINTS)
        return Event.Notice(Level.WARN, "external agent: skipped unrecognised stream-json line: $shown")
    }

    // A `tool_call` line's `call_id`, its tool name (`readToolCall` is `read`), `args` and `result`.
    private class Tool(
        val id: String,
        val name: String,
        val input: JsonElement,
        val result: JsonElement?,
    )

    private fun tool(value: JsonObject): Tool? {
        val id = value.str("call_id")
        val entry = (value["tool_call"] as? JsonObject)?.entries?.firstOrNull()
        if (id == null || entry == null) return null
        val body = entry.value as? JsonObject
        return Tool(id, entry.key.removeSuffix(TOOL_SUFFIX), body?.get("args") ?: JsonNull, body?.get("result"))
    }

    // An assistant line's text parts, joined; `null` when it has none.
    private fun assistant(value: JsonObject): List<Event>? {
        val content = (value["message"] as? JsonObject)?.get("content") as? JsonArray
        val parts =
            content
                .orEmpty()
                .mapNotNull { it as? JsonObject }
                .filter { it.str("type") == "text" }
                .mapNotNull { it.str("text") }
        if (parts.isEmpty()) return null
        val item = ItemId.new()
        return listOf(Event.ItemStarted(item, ItemKind.AssistantMessage(parts.joinToString(""))), Event.ItemDone(item))
    }

    private companion object {
        // The longest slice of an unrecognised line quoted in its notice: the line may be a megabyte of JSON.
        const val QUOTE_CHARS = 200
        const val TOOL_SUFFIX = "ToolCall"
        const val UNKNOWN = "unknown"
        const val ELLIPSIS = "…"

        // Unicode scalar values, as the archive's Rust counted the quote, not terminal columns.
        val CODE_POINTS = DisplayWidth { text -> text.length - text.count { it.isLowSurrogate() } }
    }
}

private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
