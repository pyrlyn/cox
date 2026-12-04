package cox.tui

import cox.protocol.CallId
import cox.protocol.Event
import cox.protocol.ItemId
import cox.protocol.ItemKind
import cox.protocol.Job
import cox.protocol.ModelId
import cox.protocol.Risk
import cox.protocol.StopReason
import cox.protocol.Tier
import cox.protocol.ToolCall
import cox.protocol.ToolResult
import cox.protocol.TurnId
import cox.protocol.Usage
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// The archive screenshots' helpers: one session event each, the way a running turn sends them.

fun State.ev(event: Event) {
    update(this, Msg.Session(event))
}

fun State.user(text: String) = ev(Event.ItemStarted(ItemId.new(), ItemKind.UserMessage(text, emptyList())))

fun State.startTurn(seq: Int = 1): TurnId =
    TurnId.new().also { ev(Event.TurnStarted(it, seq, Job.Main, Tier.CODE, ModelId("claude-sonnet-5"))) }

fun State.usage(
    turn: TurnId,
    input: Int,
    cached: Int,
    cost: Double,
) = ev(Event.Usage(turn, Usage(input, 640, cached, 0, false, cost, 1_800)))

fun State.endTurn(turn: TurnId) = ev(Event.TurnDone(turn, StopReason.EndTurn))

fun State.tool(
    name: String,
    subject: String,
    risk: Risk,
    output: String,
): CallId {
    val id = CallId.new()
    val input = buildJsonObject { put(if (name == "bash") "command" else "path", subject) }
    ev(Event.ToolCallRequested(ToolCall(id, name, input, risk, subject)))
    ev(Event.ToolCallOutput(id, output))
    return id
}

fun State.toolDone(
    call: CallId,
    visible: String,
    structured: JsonElement? = null,
    ok: Boolean = true,
    durationMs: Long = 12,
) = ev(
    Event.ToolCallDone(
        call,
        ToolResult(ok, visible, null, visible.encodeToByteArray().size.toLong(), durationMs, null, structured),
    ),
)

fun State.reply(
    text: String,
    done: Boolean,
) {
    val item = ItemId.new()
    ev(Event.ItemStarted(item, ItemKind.AssistantMessage("")))
    ev(Event.TextDelta(item, text))
    if (done) ev(Event.ItemDone(item))
}
