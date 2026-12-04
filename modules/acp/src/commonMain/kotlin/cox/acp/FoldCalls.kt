package cox.acp

import cox.jsonrpc.obj
import cox.jsonrpc.text
import cox.patch.unifiedDiff
import cox.protocol.CallId
import cox.protocol.Diff
import cox.protocol.Event
import cox.protocol.ItemId
import cox.protocol.ItemKind
import cox.protocol.Risk
import cox.protocol.ToolCall
import cox.protocol.ToolResult
import cox.sanitize.sanitize
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

/**
 * The cox tool and risk an ACP tool kind stands for. A kind cox cannot rate read-only (execute, think, other, none)
 * is rated as `bash`, so a call is rated the same whether the agent asks about it or only reports it.
 */
internal fun kindTool(kind: String?): Pair<String, Risk> =
    when (kind) {
        "read" -> "read" to Risk.READ_ONLY
        "search" -> "grep" to Risk.READ_ONLY
        "fetch" -> "web_fetch" to Risk.READ_ONLY
        "edit", "move" -> "edit" to Risk.WRITE
        "delete" -> "edit" to Risk.DESTRUCTIVE
        else -> "bash" to Risk.EXEC
    }

/**
 * The agent's tool calls of one turn, by their ACP `toolCallId`. Each is shown as run by the agent, never as an
 * approval: the agent's own calls run inside its sandboxed process.
 */
internal class FoldCalls {
    private class Call(
        val item: ItemId,
        val id: CallId,
        val startedMs: Long,
    ) {
        /** The text so far: ACP replaces a call's content on each update, so this is what the next delta extends. */
        var output: String = ""
        var diff: Diff? = null
        var done: Boolean = false
    }

    private val calls = LinkedHashMap<String, Call>()

    fun has(key: String): Boolean = key in calls

    /** A new call: its item and the request, named by the agent's sanitized title. */
    fun open(
        key: String,
        title: String,
        kind: String?,
        input: JsonElement?,
        atMs: Long,
    ): List<Event> {
        val name = sanitize(title)
        val call = ToolCall(CallId.new(), name, input ?: JsonNull, kindTool(kind).second, name)
        val item = ItemId.new()
        calls[key] = Call(item, call.id, atMs)
        return listOf(Event.ItemStarted(item, ItemKind.ToolCall(call)), Event.ToolCallRequested(call))
    }

    /**
     * New content becomes output (only the part past what was shown), a diff is kept for the call's end, and a final
     * status ends the call.
     */
    fun apply(
        key: String,
        content: List<JsonElement>?,
        status: String?,
        atMs: Long,
    ): List<Event> {
        val call = calls[key]?.takeUnless { it.done } ?: return emptyList()
        val out = ArrayList<Event>()
        if (content != null) {
            val text = sanitize(content.joinToString("") { part(call, it as? JsonObject) })
            val delta = text.removePrefix(call.output)
            if (delta.isNotEmpty()) out += Event.ToolCallOutput(call.id, delta)
            if (text.isNotEmpty()) call.output = text
        }
        when (status) {
            ToolStatus.COMPLETED -> out += finish(call, ok = true, atMs = atMs)
            ToolStatus.FAILED -> out += finish(call, ok = false, atMs = atMs)
        }
        return out
    }

    /** Ends every call still open when the turn ends, oldest first, and forgets them all. */
    fun finishAll(
        ok: Boolean,
        atMs: Long,
    ): List<Event> {
        val open = calls.values.filter { !it.done }.sortedBy { it.startedMs }
        calls.clear()
        return open.flatMap { finish(it, ok, atMs) }
    }

    /** One content part's text; a diff is kept aside instead, and a terminal is named. */
    private fun part(
        call: Call,
        part: JsonObject?,
    ): String =
        when (part?.text("type")) {
            "content" -> {
                part
                    .obj("content")
                    ?.takeIf { it.text("type") == "text" }
                    ?.text("text")
                    .orEmpty()
            }

            "diff" -> {
                "".also { call.diff = diff(part) }
            }

            "terminal" -> {
                "[terminal ${part.text("terminalId").orEmpty()}]\n"
            }

            else -> {
                ""
            }
        }

    /** Ends [call]: its result with the output and diff it gathered, then its item. */
    private fun finish(
        call: Call,
        ok: Boolean,
        atMs: Long,
    ): List<Event> {
        call.done = true
        val visible = call.output
        val result =
            ToolResult(
                ok = ok,
                visible = visible,
                bytes = visible.encodeToByteArray().size.toLong(),
                durationMs = (atMs - call.startedMs).coerceAtLeast(0),
                diff = call.diff.also { call.diff = null },
            )
        return listOf(Event.ToolCallDone(call.id, result), Event.ItemDone(call.item))
    }

    private companion object {
        /** ACP's whole-file `oldText` and `newText` as a unified diff; no `oldText` means the agent made the file. */
        fun diff(part: JsonObject): Diff {
            val label = sanitize(part.text("path").orEmpty())
            val unified = unifiedDiff(part.text("oldText").orEmpty(), part.text("newText").orEmpty(), label, label)
            return Diff(label, sanitize(unified))
        }
    }
}
