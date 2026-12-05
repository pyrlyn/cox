package cox.pluginhost

import cox.protocol.CallId
import cox.protocol.CompactReason
import cox.protocol.CoxJson
import cox.protocol.Event
import cox.protocol.ItemId
import cox.protocol.ItemKind
import cox.protocol.Job
import cox.protocol.SerdeDouble
import cox.protocol.Tier
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The context `cox_context` answers (the archive's `context.rs`): the session id, cwd, tier and model, usage totals,
 * the last [ITEMS] transcript items with their assembled text, the todo list and the compactions. The host folds it
 * from the session's events, never from an assembled request; one per session, shared by its plugins.
 *
 * Redaction runs when the snapshot is read, over the assembled text: a secret streamed across two text deltas is
 * whole by then, where scrubbing each event alone would miss it.
 */
public class SessionContext {
    private class Entry(
        val id: String,
        val kind: String,
        val tool: String?,
        val ok: Boolean?,
        val text: String,
        val item: ItemId?,
    ) {
        fun appended(more: String) = Entry(id, kind, tool, ok, text + more, item)

        // `tool` and `ok` are left out when absent, as the archive's serializer skipped them.
        fun json() =
            JsonObject(
                buildMap {
                    put("id", JsonPrimitive(id))
                    put("kind", JsonPrimitive(kind))
                    tool?.let { put("tool", JsonPrimitive(it)) }
                    ok?.let { put("ok", JsonPrimitive(it)) }
                    put("text", JsonPrimitive(text))
                },
            )
    }

    private class Compaction(
        val beforeTokens: Int,
        val afterTokens: Int,
        val reason: CompactReason,
    ) {
        fun json() =
            JsonObject(
                mapOf(
                    "before_tokens" to JsonPrimitive(beforeTokens),
                    "after_tokens" to JsonPrimitive(afterTokens),
                    "reason" to CoxJson.encodeToJsonElement(CompactReason.serializer(), reason),
                ),
            )
    }

    private data class Totals(
        val inputTokens: Long = 0,
        val outputTokens: Long = 0,
        val cacheReadTokens: Long = 0,
        val cacheWriteTokens: Long = 0,
        val costUsd: Double = 0.0,
    ) {
        operator fun plus(usage: cox.protocol.Usage) =
            Totals(
                inputTokens + usage.inputTokens,
                outputTokens + usage.outputTokens,
                cacheReadTokens + usage.cacheReadTokens,
                cacheWriteTokens + usage.cacheWriteTokens,
                costUsd + usage.costUsd,
            )

        fun json() =
            JsonObject(
                mapOf(
                    "input_tokens" to JsonPrimitive(inputTokens),
                    "output_tokens" to JsonPrimitive(outputTokens),
                    "cache_read_tokens" to JsonPrimitive(cacheReadTokens),
                    "cache_write_tokens" to JsonPrimitive(cacheWriteTokens),
                    "cost_usd" to CoxJson.encodeToJsonElement(SerdeDouble, costUsd),
                ),
            )
    }

    private data class Snapshot(
        val session: String? = null,
        val cwd: String? = null,
        val tier: Tier? = null,
        val model: String? = null,
        val usage: Totals = Totals(),
        val items: List<Entry> = emptyList(),
        val todo: JsonElement = JsonNull,
        val compactions: List<Compaction> = emptyList(),
        // A `todo` call waiting for its result.
        val pendingTodo: Pair<CallId, JsonElement>? = null,
    ) {
        fun pushed(entry: Entry) = copy(items = (items + entry).takeLast(ITEMS))
    }

    private val state = Shared(Snapshot())

    /** Folds one event, in rollout order. */
    public fun fold(event: Event) {
        state.modify { folded(it, event) to Unit }
    }

    /** The snapshot as `cox_context` answers it, every string redacted. */
    public fun snapshot(): JsonElement = redacted(json(state.value))

    private fun folded(
        s: Snapshot,
        event: Event,
    ): Snapshot =
        when (event) {
            is Event.SessionStarted -> {
                s.copy(session = event.session.value, cwd = event.cwd)
            }

            is Event.TurnStarted -> {
                if (event.job ==
                    Job.Main
                ) {
                    s.copy(tier = event.tier, model = event.model.value)
                } else {
                    s
                }
            }

            is Event.ModelSwitched -> {
                if (s.tier == event.tier) s.copy(model = event.to.value) else s
            }

            is Event.ItemStarted -> {
                started(s, event.item, event.kind)
            }

            is Event.TextDelta -> {
                delta(s, event.item, event.text)
            }

            is Event.ToolCallDone -> {
                done(s, event)
            }

            is Event.Usage -> {
                s.copy(usage = s.usage + event.usage)
            }

            is Event.Compacted -> {
                s.copy(compactions = s.compactions + Compaction(event.beforeTokens, event.afterTokens, event.reason))
            }

            else -> {
                s
            }
        }

    private fun started(
        s: Snapshot,
        item: ItemId,
        kind: ItemKind,
    ): Snapshot {
        val entry = entry(item, kind) ?: return s
        val todo = kind as? ItemKind.ToolCall
        val pending =
            if (todo != null && todo.call.name == TODO_TOOL) {
                todo.call.id to ((todo.call.input as? JsonObject)?.get(TODO_ITEMS) ?: JsonNull)
            } else {
                s.pendingTodo
            }
        return s.copy(pendingTodo = pending).pushed(entry)
    }

    private fun delta(
        s: Snapshot,
        item: ItemId,
        text: String,
    ): Snapshot {
        val at = s.items.indexOfLast { it.item == item }
        if (at < 0) return s
        return s.copy(items = s.items.toMutableList().also { it[at] = it[at].appended(text) })
    }

    // The todo list follows only a successful `todo` call, and only the one that is waiting.
    private fun done(
        s: Snapshot,
        event: Event.ToolCallDone,
    ): Snapshot {
        val pending = s.pendingTodo
        val todoDone = event.result.ok && pending != null && pending.first == event.callId
        val after =
            if (todoDone) s.copy(todo = pending.second, pendingTodo = null) else s
        val result = Entry(event.callId.value, TOOL_RESULT, null, event.result.ok, event.result.visible, null)
        return after.pushed(result)
    }

    private fun json(s: Snapshot): JsonElement =
        JsonObject(
            mapOf(
                "session" to text(s.session),
                "cwd" to text(s.cwd),
                "tier" to (s.tier?.let { CoxJson.encodeToJsonElement(Tier.serializer(), it) } ?: JsonNull),
                "model" to text(s.model),
                "usage" to s.usage.json(),
                "items" to JsonArray(s.items.map { it.json() }),
                "todo" to s.todo,
                "compactions" to JsonArray(s.compactions.map { it.json() }),
            ),
        )

    private fun text(value: String?): JsonElement = value?.let(::JsonPrimitive) ?: JsonNull

    public companion object {
        /** How many transcript items the snapshot keeps. */
        public const val ITEMS: Int = 50

        private const val TODO_TOOL = "todo"
        private const val TODO_ITEMS = "items"
        private const val TOOL_RESULT = "tool_result"

        // The entry an item starts, or null for thinking and a tool result's own item, which the transcript a plugin
        // sees does not show.
        private fun entry(
            item: ItemId,
            kind: ItemKind,
        ): Entry? {
            val (name, tool, text) =
                when (kind) {
                    is ItemKind.UserMessage -> Triple("user", null, kind.text)
                    is ItemKind.AssistantMessage -> Triple("assistant", null, kind.text)
                    is ItemKind.ToolCall -> Triple("tool_call", kind.call.name, kind.call.subject)
                    is ItemKind.Summary -> Triple("summary", null, kind.text)
                    is ItemKind.Notice -> Triple("notice", null, kind.text)
                    is ItemKind.Thinking, is ItemKind.ToolResult -> return null
                }
            return Entry(item.value, name, tool, null, text, item)
        }
    }
}
